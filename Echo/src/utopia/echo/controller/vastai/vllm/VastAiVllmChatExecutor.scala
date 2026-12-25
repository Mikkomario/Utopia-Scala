package utopia.echo.controller.vastai.vllm

import utopia.access.model.enumeration.Status.BadRequest
import utopia.annex.controller.RequestQueue
import utopia.annex.model.response.RequestNotSent.{RequestSendingFailed, RequestWasDeprecated}
import utopia.annex.model.response.{RequestFailure, RequestResult, Response}
import utopia.disciple.controller.Gateway
import utopia.disciple.model.request.Timeout
import utopia.echo.controller.chat.BufferingChatRequestExecutor
import utopia.echo.controller.client.VastAiApiClient
import utopia.echo.controller.vastai.vllm.VastAiVllmChatExecutor.maxRetries
import utopia.echo.controller.vastai.{InstanceReuseLogic, SelectOffer}
import utopia.echo.model.enumeration.ModelParameter.ContextTokens
import utopia.echo.model.enumeration.ServiceState
import utopia.echo.model.llm.{LlmDesignator, LlmVramUse}
import utopia.echo.model.request.ChatParams
import utopia.echo.model.request.openai.BufferedOpenAiChatCompletionRequest
import utopia.echo.model.request.vastai.DestroyInstance
import utopia.echo.model.response.openai.BufferedOpenAiReply
import utopia.echo.model.tokenization.{RequestCount, TokenCount}
import utopia.echo.model.unit.ByteCount
import utopia.echo.model.vastai.instance.InstanceState.{Active, Loading, Stopped, Unknown}
import utopia.echo.model.vastai.instance.{BasicInstanceInfo, NewInstanceFoundation, VastAiInstance}
import utopia.echo.model.vastai.process.VastAiServiceState.Hosting
import utopia.echo.model.vastai.process.VastAiServiceState.VastAiServicePhase.{NotStarted, Serving, Stopping}
import utopia.echo.model.vastai.process.{VastAiVllmChatExecutorStatus, VastAiVllmProcessorStatus}
import utopia.echo.model.vastai.settings.VastAiVllmChatExecutorSettings
import utopia.echo.model.vastai.settings.VastAiVllmChatExecutorSettings.VastAiVllmChatExecutorSettingsWrapper
import utopia.flow.async.AsyncExtensions._
import utopia.flow.async.context.{AccessQueue, MappingFunnel, Scheduler}
import utopia.flow.async.process.WaitTarget.WaitDuration
import utopia.flow.async.process._
import utopia.flow.collection.CollectionExtensions._
import utopia.flow.collection.immutable.caching.cache.Cache
import utopia.flow.collection.immutable.{Empty, OptimizedIndexedSeq, Pair, Single}
import utopia.flow.event.listener.ChangeListener
import utopia.flow.event.model.ChangeResponse.{Continue, Detach}
import utopia.flow.event.model.ChangeResponsePriority.After
import utopia.flow.generic.casting.ValueConversions._
import utopia.flow.generic.model.immutable.Model
import utopia.flow.operator.MaybeEmpty
import utopia.flow.parse.file.KeptOpenWriter
import utopia.flow.time.Now
import utopia.flow.time.TimeExtensions._
import utopia.flow.util.StringExtensions._
import utopia.flow.util.logging.Logger
import utopia.flow.util.result.TryExtensions._
import utopia.flow.view.immutable.View
import utopia.flow.view.mutable.async.Volatile
import utopia.flow.view.mutable.eventful.CopyOnDemand
import utopia.flow.view.mutable.{Pointer, Settable}

import java.net.ServerSocket
import java.time.Instant
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.language.implicitConversions
import scala.util.{Failure, Success, Try}

object VastAiVllmChatExecutor
{
	// ATTRIBUTES   --------------------
	
	private val maxRetries = 8
	
	
	// IMPLICIT    ------------------------
	
	// Implicitly treats this object as a factory
	implicit def objectAsFactory(o: VastAiVllmChatExecutor.type)(implicit log: Logger): VastAiVllmChatExecutorFactory =
		o.withSettings(VastAiVllmChatExecutorSettings.default)
	
	
	// OTHER    -------------------------------
	
	/**
	 * @param settings Settings to apply
	 * @return A factory for constructing new processors
	 */
	def withSettings(settings: VastAiVllmChatExecutorSettings) = new VastAiVllmChatExecutorFactory(settings)
			
	
	// NESTED   -------------------------------
	
	class VastAiVllmChatExecutorFactory(override val executorSettings: VastAiVllmChatExecutorSettings)
		extends VastAiVllmChatExecutorSettingsWrapper[VastAiVllmChatExecutorFactory]
	{
		// IMPLEMENTED  -----------------------
		
		override def withSettings(settings: VastAiVllmChatExecutorSettings): VastAiVllmChatExecutorFactory =
			new VastAiVllmChatExecutorFactory(settings)
			
		
		// OTHER    ---------------------------
		
		/**
		 * @param selectOffer Logic for selecting Vast AI offers to take
		 * @param modelSize Size of the used model, including how much VRAM should be reserved for requests.
		 *                  If multiple models are used, the size of the largest model should be returned.
		 * @param assumedVram VRAM amount assumed before any instances have been reserved.
		 *                    Used for calculating the default maximum context size.
		 * @param chooseSetup A function for choosing the image or Vast AI template to use
		 *                    and for specifying vLLM-related settings.
		 *
		 *                    Accepts three values:
		 *                    1. Selected offer or the reused Vast AI instance
		 *                    1. Applied maximum context size
		 *                    1. Whether an instance was reused
		 *
		 *                    Yields three values:
		 *                    1. Instance-creation settings. These are ignored in instance reuse.
		 *                    1. Expected initial vLLM service state at the remote instance
		 *                    1. Name of the model to start vLLM with.
		 *                       Optional if vLLM is started automatically by the image / template.
		 * @param exc Implicit execution context
		 * @param scheduler Implicit Scheduler
		 * @param vastAiClient Implicit Vast AI -interfacing client
		 * @return A new chat-executor
		 */
		def apply(selectOffer: SelectOffer, modelSize: LlmVramUse, assumedVram: ByteCount)
		         (chooseSetup: (BasicInstanceInfo, TokenCount, Boolean) => (NewInstanceFoundation, ServiceState, String))
		         (implicit exc: ExecutionContext, scheduler: Scheduler, vastAiClient: VastAiApiClient) =
			new VastAiVllmChatExecutor(selectOffer, modelSize, assumedVram, executorSettings)(chooseSetup)
	}
}

/**
 * Executes buffered chat requests using multiple Vast AI instances + vLLM servers.
 * @param selectOffer Logic for selecting Vast AI offers to take
 * @param modelVramRequirements Information about how much VRAM the used LLM requires.
 *                              If multiple models are used, the size of the largest model should be returned.
 * @param assumedVram VRAM amount assumed before any instances have been reserved.
 *                    Used for calculating the default maximum context size.
 * @param settings Applied settings
 * @param chooseSetup A function for choosing the image or Vast AI template to use
 *                    and for specifying vLLM-related settings.
 *
 *                    Accepts three values:
 *                    1. Selected offer or the reused Vast AI instance
 *                    1. Applied maximum context size
 *                    1. Whether an instance was reused
 *
 *                    Yields three values:
 *                    1. Instance-creation settings. These are ignored in instance reuse.
 *                    1. Expected initial vLLM service state at the remote instance
 *                    1. Name of the model to start vLLM with.
 *                       Optional if vLLM is started automatically by the image / template.
 * @param exc Implicit execution context
 * @param vastAiClient Implicit Vast AI -interfacing client
 * @author Mikko Hilpinen
 * @since 03.03.2026, v1.5
 */
class VastAiVllmChatExecutor(selectOffer: SelectOffer, modelVramRequirements: LlmVramUse, assumedVram: ByteCount,
                             settings: VastAiVllmChatExecutorSettings)
                            (chooseSetup: (BasicInstanceInfo, TokenCount, Boolean) => (NewInstanceFoundation, ServiceState, String))
                            (implicit exc: ExecutionContext, scheduler: Scheduler, vastAiClient: VastAiApiClient)
	extends BufferingChatRequestExecutor[BufferedOpenAiReply] with Breakable
{
	import settings.vllmSettings.serviceSettings.processSettings.log
	
	// ATTRIBUTES   -----------------------
	
	private val gateway = Gateway(maxConnectionsPerRoute = settings.maxConnectionsPerInstance,
		maxConnectionsTotal = settings.maxConnectionsPerInstance * settings.maxInstanceCount,
		maximumTimeout = Timeout(read = settings.noResponseTimeout, manager = settings.noResponseTimeout),
		disableTrustStoreVerification = true)
	/**
	 * A pointer for acquiring unique port numbers
	 */
	private val portCounter = {
		// Continuously generates new port numbers
		val p = Volatile(18001)
		Iterator.continually { p.getAndUpdate { _ + 1 } }
			// Makes sure only to yield available ports
			.filter { port => Try { new ServerSocket(port).close() }.isSuccess }
	}
	
	/**
	 * A pointer that contains IDs of instances that were only stopped instead of destroyed.
	 * These are reused with priority and may be destroyed when this process completes.
	 */
	private val stoppedInstanceIdsP = Volatile.emptySeq[Int]
	
	private val vllmSettings = settings.vllmSettings.usingGateway(gateway)
		.reusingInstancesWith({
			// Case: Preserves some instances instead of destroying them
			//       => Applies reuse logic that uses those stopped instances
			if (settings.stopInstanceCount > 0) {
				val reuseStopped = ReuseStoppedInstances.onlyReusable.filter { instances =>
					if (instances.isEmpty)
						instances
					else {
						val stoppedIds = stoppedInstanceIdsP.value
						// Case: Using a custom label => Also reuses instances with that label
						settings.instanceLabel.ifNotEmpty match {
							case Some(label) =>
								instances.filter { instance =>
									instance.label == label || stoppedIds.contains(instance.id)
								}
							case None => instances.filter { instance => stoppedIds.contains(instance.id) }
						}
					}
				}
				reuseStopped || settings.instanceReuseLogic
			}
			// Case: Destroys all instances by default => Applies reuse logic from the received settings, only
			else
				settings.instanceReuseLogic
		})
		// Rotates the used local ports
		.withPortForwarding(View {
			val remotePort = settings.forwardedPorts match {
				case Some(ports) => ports.value.second
				case None => 8000
			}
			Pair(portCounter.next(), remotePort)
		})
		// Limits the applied status check frequency during hosting
		.updatingStatusEvery(
			settings.statusCheckIntervalDuringLoading,
			settings.statusCheckIntervalDuringRunning max (settings.maxInstanceCount * 1.5).seconds)
		.withDestructionLogic { (instance, runTime, apiHosted) =>
			// Checks the custom logic first
			if (settings.shouldDestroy(instance, runTime, apiHosted)) {
				// Case: Stopping is not enabled or this system has already been requested to stop
				//       without keeping stopped instances
				//       => Destroys all instances
				if (settings.stopInstanceCount <= 0 || (stopFlag.isSet && !settings.preservesStoppedInstances))
					true
				// Case: There's still space in reserved / stopped instances
				//       => Stops the instance unless the instance status/state is not promising
				else if (stoppedInstanceIdsP.value.size < settings.stopInstanceCount) {
					val stops = instance.status.actual.value match {
						case Loading | Active => apiHosted || runTime < settings.reuseSetupTimeout
						case _: Unknown => apiHosted
						case _ => false
					}
					// Case: Stops the instance instead of destroying it => Remembers the instance ID
					if (stops) {
						debugLog(s"Stops #${ instance.id } instead of destroying it.")
						stoppedInstanceIdsP :+= instance.id
					}
					else
						debugLog(s"Destroys ${ instance.id } instead of stopping it.")
					!stops
				}
				// Case: Enough reserved instances as is => Destroys this instance
				else {
					debugLog(s"Destroys instance #${ instance.id } because there's enough reserved instances.")
					true
				}
			}
			// Case: Custom logic override => Stops the instance instead of destroying it.
			//                                Also, these don't count towards the reserved instances.
			else {
				debugLog(s"Custom logic determined that instance #${
					instance.id } should be stopped instead of destroyed.")
				stoppedInstanceIdsP :+= instance.id
				false
			}
		}
	
	/**
	 * Maximum context size applied by default / before there are any instances reserved.
	 * The actual maximum context size is based on [[modelVramRequirements]] and available VRAM.
	 */
	private val defaultMaxContextSize = contextSizeOn(assumedVram)
	
	/**
	 * Caches the generated LLM designators
	 */
	private val llmCache = Cache { model: String => LlmDesignator(model, thinks = settings.thinks(model)) }
	/**
	 * Set to true once this executor should terminate
	 */
	private val stopFlag = Settable()
	
	/**
	 * Counts the number of consecutive failures to acquire a Vast AI instance.
	 * If this reaches 50, this executor stops.
	 */
	private val consecutiveGetInstanceFailuresP = Volatile(0)
	
	/**
	 * Contains requests received while no processors were available.
	 * Cleared once processors become available.
	 */
	private val _queue = Volatile.eventful.emptySeq[QueuedTask]
	private val hasQueueFlag = _queue.nonEmptyFlag
	
	/**
	 * Contains the number of instances that should be started at any time.
	 * This is increased based on demand, and decreased when instances become idle.
	 */
	private val targetInstanceCountP = Volatile.eventful(if (settings.startsLazily) 0 else settings.coreInstanceCount)
	/**
	 * A decreasing counter for request tokens that triggers a target instance count update when it reaches 0.
	 */
	private val pendingTokensCheckThresholdP = Volatile(0)
	/**
	 * A decreasing counter for queued requests that triggers a target instance count update when it reaches 0.
	 */
	private val queueSizeCheckThresholdP = Volatile(0)
	
	/**
	 * Used for limiting instance-creation to one instance at a time
	 */
	private val createInstanceAccess = new AccessQueue(())
	
	/**
	 * Contains the utilized processors.
	 */
	private val processorsP = Volatile.eventful.emptySeq[Processor]
	/**
	 * A pointer that lists the processors that are/were usable.
	 * Updated (manually) whenever API hosting starts or ends.
	 */
	private val usableProcessorsP = CopyOnDemand { processors.filter { _.usable } }
	
	/**
	 * A pointer that contains the maximum context size of the largest available Vast AI instance,
	 * or the default context size.
	 *
	 * Needs to be updated manually as processes become available or unavailable.
	 */
	private val maxContextSizeP = CopyOnDemand[TokenCount] {
		processors.iterator.filter { _.phase < Stopping }.flatMap { _.maxContextSize }.maxOption
			.getOrElse(defaultMaxContextSize)
	}
	/**
	 * A pointer that contains the maximum context size of the largest available Vast AI instance,
	 * or the default context size.
	 */
	// A public-facing version of maxContextSizeP. Omits the safety margin, which is added to the incoming requests.
	val maxContextSizePointer = maxContextSizeP.lightMap { _ - settings.contextSafetyMargin * 2 - 1 }
	
	/**
	 * A process that shuts down idle and partially used processors.
	 * None if no such process is needed.
	 * Must be restarted at times.
	 */
	private val idleShutdownProcess = {
		if (settings.idleShutdownThreshold.isFinite || settings.partialUseShutdownThreshold.isFinite)
			Some(LoopingProcess.restartable.after(settings.idleShutdownThreshold) { _ =>
				// Case: Queue is not empty => Waits before shutting down any instances
				if (hasQueueFlag.isSet)
					Some(30.seconds)
				else {
					val shutdownTriggered = shutdownUnusedProcessors()
					
					// Schedules the next check
					val stillRemaining = processors.filter { p => p.phase == Serving && !p.wasRequestedToStop }
					val nextCheck = Pair[Option[Instant]](
						// Option A: The next idle shutdown threshold
						stillRemaining.iterator.map { _.lastRequestTime }
							.minOption.map { _ + settings.idleShutdownThreshold },
						// Option B: The next partial use shutdown threshold (applied to the second partially used instance)
						stillRemaining.iterator.filter { _.notFullyUtilized }
							.map { _.lastPendingEndTime }.toOptimizedSeq.sorted.lift(1)
							.map { _ + settings.partialUseShutdownThreshold })
						.iterator.flatten.minOption match
					{
						case Some(earliestThreshold) =>
							val now = Now.toInstant
							if (shutdownTriggered)
								earliestThreshold.max(now + settings.maxInstanceShutdownFrequency)
							else if (earliestThreshold <= now)
								now + settings.maxInstanceShutdownFrequency
							else
								earliestThreshold
						
						case None => Now + settings.idleShutdownThreshold
					}
					Some(nextCheck)
				}
			})
		// Case: Idle shutdown is disabled => No process needed
		else
			None
	}
	
	/**
	 * Contains the future of the current / latest queue-clearance process.
	 * Used for limiting clearing to a single process.
	 */
	private val clearQueueFutureP = Volatile(Future.successful(true))
	/**
	 * A listener for usable processors, which activates queue-clearing, if possible & appropriate.
	 */
	private val clearQueueListener: ChangeListener[Seq[Processor]] = ChangeListener[Seq[Processor]] { e =>
		// Case: Processors are now available => Prepares to clear the queue
		if (e.newValue.exists { _.usable })
			clearQueueFutureP.mutate { f =>
				// Case: Previous clearance had completed => Starts a new clearance process
				if (f.isCompleted) {
					debugLog("Starts clearing the queue")
					val newFuture = clearQueue()
					newFuture.forFailure { log(_, "Unexpected failure while clearing the queue") }
					Some(newFuture) -> newFuture
				}
				// Case: Clearance already pending => Won't do anything
				else
					None -> f
			} match {
				// Case: New clearance => Schedules another if it fails (unless stopped)
				case Some(clearanceCompletion) =>
					Detach.and(After) {
						clearanceCompletion.onComplete { result =>
							debugLog(s"Queue clearance completed with $result")
							result.logWithMessage("Unexpected failure while clearing the queue")
							if (result.toOption.forall { !_ } && stopFlag.isNotSet)
								scheduleQueueClearance()
						}
					}
				case None => Detach
			}
		// Case: Clients are not yet available => Continues listening
		else
			Continue
	}
	
	private val regeneratorWaitLock = new AnyRef
	private val regenerator = LoopingProcess.restartable.withWaitLock(regeneratorWaitLock) { hurryFlag =>
		// Case: Stopped => Exits this loop
		if (stopFlag.isSet || hurryFlag.value)
			None
		else {
			// Checks how much capacity there is for new processes
			// Case: No capacity => Waits until the next call (or checks after 5 mins)
			if (remainingProcessorCapacity <= 0) {
				debugLog("No capacity for generating")
				Some(WaitDuration(5.minutes).breakable)
			}
			// Case: The current processor capacity meets the ongoing demand
			//       => Instead of activating a new processor, decreases the target count
			else if (processors.exists { p => p.usable && p.notFullyUtilized }) {
				debugLog("Decreases processor target instead of starting a new instance (not enough demand)")
				targetInstanceCountP.update { _ - 1 }
				Some(WaitDuration(5.minutes).breakable)
			}
			// Case: Capacity available => Starts a new instance
			else {
				// Waits until the new instance has been created
				debugLog("Generating")
				val continueDelay = startNewInstance().waitFor() match {
					case Success(process) =>
						process.completionFuture.onComplete { _ => WaitUtils.notify(regeneratorWaitLock) }
						10.seconds
					case Failure(error) =>
						log(error, "Failed to start a Vast AI instance")
						30.seconds
				}
				
				// Schedules the next loop
				// Case: More capacity is available => Continues to generate the next instance after a short delay
				if (remainingProcessorCapacity > 0)
					Some(WaitDuration(continueDelay))
				// Case: No more capacity => Waits until one of the processes completes (checks after 5 mins anyway)
				else
					Some(WaitDuration(5.minutes).breakable)
			}
		}
	}
	
	
	// INITIAL CODE -----------------------
	
	registerToStopOnceJVMCloses()
	
	// Whenever the target instance count increases (which may be immediately), starts preparing new instances
	targetInstanceCountP.addListenerAndSimulateEvent(0) { e =>
		if (stopFlag.isSet)
			Detach
		else {
			if (e.newValue > e.oldValue) {
				WaitUtils.notify(regeneratorWaitLock)
				regenerator.runAsync()
			}
			Continue
		}
	}
	
	// Whenever the queue starts filling, schedules clearance
	hasQueueFlag.addListener { e =>
		if (e.newValue)
			scheduleQueueClearance()
		Continue
	}
	
	idleShutdownProcess.foreach { _.runAsync() }
	
	// If debug logging is enabled, starts tracking various pointers
	debugLogger.foreach { debug =>
		_queue.addContinuousListener { e => debugLogUsing(debug, s"${ e.newValue.size } requests are queued now") }
		targetInstanceCountP.addContinuousListener { e =>
			debugLogUsing(debug, s"Now targeting ${ e.newValue } instances instead of the previous ${ e.oldValue }")
		}
		processorsP.addContinuousListener { e => debugLogUsing(debug, s"Now using ${ e.newValue.size } processors") }
		usableProcessorsP.addContinuousListener { e =>
			debugLogUsing(debug, s"${ e.newValue.size } processors are now fully usable")
		}
		
		// Also prints the status regularly
		Loop.after(1.minutes) {
			debug { writer =>
				writer.println(s"${ Now.toLocalTime }: Status:")
				status.processorStates.foreach { status =>
					writer.println(s"\t- ${ status.phase.name }: ${ status.active } active + ${
						status.pending } pending")
				}
			}
			if (stopFlag.isSet && processors.isEmpty)
				None
			else
				Some(1.minutes)
		}
	}
	
	
	// COMPUTED ---------------------------
	
	/**
	 * @return The current status of this executor
	 */
	def status = VastAiVllmChatExecutorStatus(cleanProcesses().map { _.status }.sorted, _queue.size)
	
	/**
	 * Maximum request (context) size that is possible to handle without using backup executors
	 */
	def maxContextSize = safeMaxContextSize - settings.contextSafetyMargin * 2 - 1
	/**
	 * @return Maximum context size used internally
	 */
	private def safeMaxContextSize = maxContextSizeP.value
	
	/**
	 * @return Whether there's at least one Vast AI instance ready to process incoming requests
	 */
	def usable = usableProcessorsP.value.exists { _.usable }
	/**
	 * @return A future that resolves once there's at least one Vast AI instance ready to process incoming requests
	 */
	def usableFuture = usableProcessorsP.findMapFuture { processors =>
		if (processors.exists { _.usable }) Some(()) else None
	}
	/**
	 * @return Number of currently usable Vast AI instances / vLLM APIs
	 */
	def usableProcessorsCount = usableProcessorsP.value.count { _.usable }
	/**
	 * @return Number of processors that may still be added at current supply & demand levels
	 */
	private def remainingProcessorCapacity = targetInstanceCountP.value - cleanProcesses().size
	
	private def processors = processorsP.value
	
	private def debugLogger = settings.debugLogger
	
	
	// IMPLEMENTED  -----------------------
	
	override def apply(params: ChatParams): Future[RequestResult[BufferedOpenAiReply]] = {
		// Checks the required context size
		// Also adds a safety margin
		val requiredContext = params(ContextTokens).int match {
			case Some(context) => Some(context + settings.contextSafetyMargin)
			case None => settings.defaultContextSize
		}
		requiredContext match {
			case Some(tokens) =>
				// Case: Too large a request => Uses the backup executor, if available
				if (tokens > safeMaxContextSize)
					delegateToBackup(params, Response.Failure(BadRequest,
						s"Maximum context size of $safeMaxContextSize is exceeded by $tokens"))
				// Case: Suitable context size => Delegates processing to one of available clients
				else
					push(Request(params, tokens))
			
			// Case: No context size known (never recommended) => Uses the backup executor, if available
			case None =>
				delegateToBackup(params,
					RequestSendingFailed(new IllegalArgumentException("Request context size was not specified")))
		}
	}
	
	override def stop(): Future[Any] = {
		debugLog("Stop called")
		val regeneratorStopFuture = regenerator.stop()
		if (stopFlag.set()) {
			// Stops all active processors
			val processorStopFutures = processors.map { _.stop() }
			// Fails every queued request
			_queue.popAll().foreach { _.fail() }
			// Destroys all stopped instances, unless required to keep them
			val destroyFutures = {
				if (settings.preservesStoppedInstances) {
					val preservedInstanceIds = stoppedInstanceIdsP.value
					if (preservedInstanceIds.nonEmpty)
						debugLog(s"Preserving ${ preservedInstanceIds.size } previously stopped instances")
					Empty
				}
				else {
					val instanceIdsToDestroy = stoppedInstanceIdsP.popAll()
					if (instanceIdsToDestroy.nonEmpty)
						debugLog(s"Destroying ${ instanceIdsToDestroy.size } previously stopped instances")
					instanceIdsToDestroy.map { instanceId =>
						vastAiClient.send(DestroyInstance(instanceId)).map {
							case failure: RequestFailure =>
								debugLog(s"Failed to destroy instance $instanceId: ${failure.cause.getMessage}")
								log(failure.cause, "Failed to destroy a Vast AI instance",
									Model.from("instanceId" -> instanceId))
								
							case _ => ()
						}
					}
				}
			}
			scala.collection.View.concat(Single(regeneratorStopFuture), processorStopFutures, destroyFutures).future
		}
		// Case: Already requested to stop => Just yields the regenerator process stop future
		else
			regeneratorStopFuture
	}
	
	
	// OTHER    ---------------------------
	
	private def delegateToBackup(request: ChatParams, failure: => RequestFailure) =
		settings.backupExecutor match {
			case Some(backup) => backup(request)
			case None => Future.successful(failure)
		}
	
	// Notice: This request is pretty deeply recursive, being called from Processor
	private def push(request: Request): Future[RequestResult[BufferedOpenAiReply]] = {
		// Case: Already stopped => Fails
		if (stopFlag.isSet)
			Future.successful(RequestSendingFailed(
				new IllegalStateException("This request-execution interface was closed")))
		// Case: Request was deprecated => Resolves it immediately
		else if (request.params.deprecated)
			Future.successful(RequestWasDeprecated)
		else {
			// Determines the processors to target
			// In situations where most processors are loading,
			// limits the accepted request volume and queues requests instead
			// (so that we won't end up with 1M tokens in one processor and 10K in another later)
			val processors = this.processors
			val (unusableProcessors, usableProcessors) = processors.divideBy { _.usable }.toTuple
			val targetProcessors = {
				if (usableProcessors.isEmpty || usableProcessors.hasSize > unusableProcessors)
					usableProcessors
				else
					usableProcessors.filter {
						_.pending.tokens <= settings.instanceAccelerationPendingTokensThreshold.value
					}
			}
			
			// Attempts to give the request to one of the processors, preferring those least used
			targetProcessors.sortBy { _.utilizationRatio }
				.findMap { processor =>
					processor.tryPush(request).map { resultFuture =>
						// Activates more instances, if appropriate
						adjustInstanceTargetIfAppropriate(pendingTokensCheckThresholdP, request.tokens.value,
							settings.instanceActivationPendingTokensThreshold.value, 5000,
							current = {
								// Counts the threshold based on the lowest used processor
								val usableProcessors = processors.filter { _.usable }
								usableProcessors.iterator.map { _.pending.tokens }.minOption match {
									case Some(lowestUse) => lowestUse.value * usableProcessors.size
									case None => 0
								}
							}) {
							currentTarget =>
								if (processors.size < currentTarget || processors.exists { _.phase < Serving })
									currentTarget * settings.instanceAccelerationPendingTokensThreshold.value
								else
									currentTarget * settings.instanceActivationPendingTokensThreshold.value
						}
						
						// Checks whether it's possible to handle cases where the context window couldn't
						// fit into the server's maximum context (400 error, because of token-counting issues)
						processor.usableContextSize.flatMap { currentContextSize =>
							// Attempts to reserve at least 20% more space
							val nextContextSize = (currentContextSize * 1.2) min safeMaxContextSize
							if (processors.exists { _.usableContextSize.exists { _ >= nextContextSize } })
								Some(nextContextSize)
							else
								None
						} match {
							// Case: A processor with a larger max context size is available
							//       => Applies backup logic for 400 context size issues
							case Some(nextContextSize) =>
								resultFuture.flatMap {
									case failure: Response.Failure if failure.status == BadRequest =>
										debugLog(s"${ failure.message } => Delegates the request to a processor with a larger context window")
										log(s"Warning: ${ failure.message } => Delegated the request to a processor with a larger context window")
										request.asRetryWithIfPossible(failure.cause) match {
											case Some(retry) => push(retry.withTokens(nextContextSize))
											case None => Future.successful(failure)
										}
									case result => Future.successful(result)
								}
							// Case: No backup processor is available => Won't add recovery processes
							case None => resultFuture
						}
					}
				}
				// Case: No processors are available => Queues this request
				.getOrElse { queueRequest(request) }
		}
	}
	/**
	 * Actually executes a request using a specific Vast AI instance.
	 * Called from individual processors.
	 * @param request Request to process
	 * @param client Client that should handle this request
	 * @param model Model hosted by the utilized instance
	 * @param maxContextSize Maximum context size of the utilized instance
	 * @return Future of the eventual request result
	 */
	private def push(request: Request, client: RequestQueue, model: String,
	                 maxContextSize: TokenCount): Future[RequestResult[BufferedOpenAiReply]] =
	{
		// Converts the request into a full chat request
		val apiRequest = BufferedOpenAiChatCompletionRequest(
			request.params.toLlm(llmCache(model)).mapSetting(ContextTokens) { _.int match {
				case Some(maxTokens) => maxTokens min maxContextSize.value
				case None => maxContextSize.value
			} })
		
		// Adds handling for situations where instance-closing leads to request deprecation
		// Causes such requests to be attempted again
		client.push(apiRequest).future.flatMap {
			// Case: Request was marked as deprecated at a lower process level => Attempts that request again
			case RequestWasDeprecated if !apiRequest.deprecated && stopFlag.isNotSet =>
				debugLog("Processor became unavailable while processing a request => Redirects it")
				request.asRetryIfPossible match {
					case Some(retry) => push(retry)
					// Case: Can't retry anymore => Returns a failure or a deprecation, depending on earlier results
					case None =>
						request.firstError match {
							case Some(error) => Future.successful(RequestSendingFailed(error))
							case None => Future.successful(RequestWasDeprecated)
						}
				}
			// Case: Request completed or terminated for another reason, or this system stopped => Finishes
			case result => Future.successful(result)
		}
	}
	
	private def queueRequest(request: Request) = {
		val task = new QueuedTask(request)
		val queueSize = _queue.updateAndGet { _ :+ task }.size
		
		// Activates more instances, if appropriate
		adjustInstanceTargetIfAppropriate(queueSizeCheckThresholdP, 1, settings.instanceActivationQueueSizeThreshold,
			5, queueSize) { _ * settings.instanceActivationQueueSizeThreshold }
		
		task.future
	}
	
	/**
	 * Adjusts [[targetInstanceCountP]], if that is deemed appropriate
	 * @param checkThresholdP A pointer that's used for limiting these checks
	 * @param adjustment Adjustment that should be applied to 'checkThresholdP'
	 * @param thresholdIncrement Increase to 'checkThresholdP' after a check has been applied (call-by-name)
	 * @param thresholdAtMaxInstances Next 'checkThresholdP' value applied in case we're already at max instances
	 *                                (call-by-name)
	 * @param current Current instance utilization value (either pending tokens or queue size, depending on the context).
	 *                Call-by-name.
	 * @param thresholdFrom A function for calculating the next target instance increase threshold.
	 *                      Receives the current target instance count.
	 */
	private def adjustInstanceTargetIfAppropriate(checkThresholdP: Pointer[Int], adjustment: Int,
	                                              thresholdIncrement: => Int, thresholdAtMaxInstances: => Int,
	                                              current: => Int)
	                                             (thresholdFrom: Int => Int) =
	{
		// Will not adjust the target as long as there's remaining capacity in the current processors
		if (checkThresholdP.updateAndGet { _ - adjustment } <= 0) {
			// Case: Not fully utilized => Skips this adjustment and resets the check threshold
			if (processors.exists { p => p.usable && p.notFullyUtilized })
				checkThresholdP.value = thresholdIncrement
			// Case: Fully utilized => Checks whether new instances should be generated
			else
				checkThresholdP.value = targetInstanceCountP.mutate { currentTarget =>
					// Case: Already at max instances => Keeps the current target
					if (currentTarget >= settings.maxInstanceCount)
						thresholdAtMaxInstances -> currentTarget
					// Case: Below the core instance level => Activates the core instances
					else if (currentTarget < settings.coreInstanceCount)
						thresholdIncrement -> settings.coreInstanceCount
					else {
						// If there are instances which are getting ready, uses a different activation threshold
						val threshold = thresholdFrom(currentTarget)
						val overThreshold = current - threshold
						
						// Case: Enough for activation => Adjusts the target instance count
						if (overThreshold >= 0)
							(thresholdIncrement - overThreshold, currentTarget + 1)
						// Case: Not enough => Keeps the current target
						else
							-overThreshold -> currentTarget
					}
				}
		}
	}
	
	/**
	 * Schedules the next queue-clearance, which is initiated when at least one processor becomes usable.
	 */
	private def scheduleQueueClearance(): Unit =
		usableProcessorsP.addListenerAndSimulateEvent(Empty)(clearQueueListener)
	
	/**
	 * A recursive process for clearing the request queue
	 * @return A future that resolves once either:
	 *              - No processors are available
	 *              - The queue becomes empty
	 *
	 *         Yields whether the queue is now empty.
	 */
	private def clearQueue(): Future[Boolean] = {
		// Checks the usable processors
		val processors = {
			val usable = this.processors.filter { _.usable }
			val usableCount = usable.size
			// If there are multiple processors, selects those least used
			val selected = {
				if (usableCount <= 1)
					usable
				else {
					val targetProcessors = (usableCount - 1) min 3
					val sorted = usable.sortBy { _.pending.tokens }
					// Selects all processors that have no pending tasks
					val free = sorted.takeWhile { _.pending.isNotPositive }
					val freeCount = free.size
					// Always selects at least X processors
					if (freeCount >= targetProcessors)
						free
					else
						free ++ sorted.slice(freeCount, targetProcessors)
				}
			}
			selected.sortBy { _.maxContextSize.getOrElse(TokenCount.zero) }
		}
		processors.lastOption.flatMap { _.maxContextSize } match {
			case Some(maxProcessorSize) =>
				// Collects the tasks to process
				// If there are tasks that are too large for the current processors, delays them
				val tasks = _queue.mutate { queue =>
					val iter = queue.iterator
					val keepBuilder = OptimizedIndexedSeq.newBuilder[QueuedTask]
					val processBuilder = OptimizedIndexedSeq.newBuilder[QueuedTask]
					var remainingCapacity = processors.size
					
					while (remainingCapacity > 0 && iter.hasNext) {
						val next = iter.next()
						if (next.tokens > maxProcessorSize)
							keepBuilder += next
						else {
							processBuilder += next
							remainingCapacity -= 1
						}
					}
					
					processBuilder.result().sortBy { _.tokens } -> (iter ++ keepBuilder.result()).toOptimizedSeq
				}
				// Case: No tasks to process => Completes
				if (tasks.isEmpty) {
					// If there were too large tasks, fails them
					_queue.popAll().foreach { _.fail() }
					Future.successful(true)
				}
				else {
					// Assigns the tasks to the available processors
					debugLog(s"Resolves the next ${ tasks.size } queued requests")
					tasks.iterator.zipWithIndex.foreach { case (task, i) =>
						processors.view.drop(i).find { _.maxContextSize.exists { _ >= task.tokens } } match {
							case Some(processor) => task.resolveUsing(processor)
							case None => task.fail()
						}
					}
					
					// After a short delay, continues to unqueue more tasks
					// Applies a longer delay if all processors are busy
					val delay = {
						if (processors.exists { _.notFullyUtilized })
							1.seconds
						else
							20.seconds
					}
					Delay.future(delay) { clearQueue() }
				}
				
			// Case: No clients are usable => Completes
			case None => Future.successful(_queue.isEmpty)
		}
	}
	
	/**
	 * Starts a new Vast AI instance, adding it to the processor pool.
	 * Also handles automatic shutdown & removal if the instance becomes unstable, etc.
	 * @return A future that resolves when the Vast AI instance is available (although not usable),
	 *         or if failed to acquire said instance.
	 */
	private def startNewInstance() = createInstanceAccess { _ =>
		debugLog("Starting a new instance")
		// Creates and starts the process of setting up vLLM on Vast AI
		val process = VastAiVllmProcess.withSettings(vllmSettings).apply(selectOffer, modelVramRequirements.modelSize) {
			// Choose setup
			(instanceInfo, reusing) =>
				// Delegates image-choosing to the custom 'chooseSetup' function
				val maxContextSize = contextSizeOn(instanceInfo.gpu.ram)
				val (image, initialVllmState, model) = chooseSetup(instanceInfo, maxContextSize, reusing)
				(image, initialVllmState, maxContextSize, model)
		}
		processorsP :+= new Processor(process)
		debugLog(s"Now at ${ processors.size } instance processes")
		
		// Updates the usableClients when API hosting starts or ends
		process.usableClientPointer.addListener { e =>
			// Checks for client-usability
			val clientStates = e.values.map { _.map { case (client, model, _) => client -> model } }
			if (clientStates.isAsymmetric) {
				debugLog("Updating client count")
				usableProcessorsP.update()
			}
		}
		process.detailedStatePointer.addListenerAndSimulateEvent(NotStarted) { e =>
			// Checks whether the instance became available => Updates max context, if so
			if (e.values.isAsymmetricBy { _.isInstanceAvailable })
				maxContextSizeP.update()
			
			// Case: Stop process initiated => Updates max context size & stops listening
			if (e.newValue.phase >= Stopping) {
				maxContextSizeP.update()
				debugLog("Stops listening to the Vast AI process")
				Detach
			}
			else
				Continue
		}
		
		// Informs the recorder once this process finishes, and when/if an API is successfully hosted
		settings.recorder.foreach { recorder =>
			process.detailedStatePointer.addListenerAndSimulateEvent(NotStarted) { e =>
				e.newValue match {
					case Hosting(instance) =>
						recorder.onApiSetup(instance, process.startTime, process.loadCompletionTime.getOrElse(Now))
						Detach
					case state if state.phase > Serving => Detach
					case _ => Continue
				}
			}
			process.recordFuture.foreach(recorder.onProcessCompleted)
		}
		
		// After adding process listeners, starts the process
		process.runAsync()
		
		// The next instance may be acquired once the process is in loading state / instance has been acquired
		process.detailedStatePointer
			.futureWhere { state => state.isInstanceAvailable || state.phase >= Stopping }
			.flatMap { state =>
				if (state.isInstanceAvailable) {
					consecutiveGetInstanceFailuresP.value = 0
					Future.successful(process)
				}
				// Case: Failed to acquire an instance
				//       => Waits for a while before attempting to get the next instance
				else {
					log("Warning: Failed to acquire an instance")
					// Checks whether there were too many instance-acquisition failures
					val consecutiveFailures = consecutiveGetInstanceFailuresP.updateAndGet { _ + 1 }
					// Case: Too many failures => Stops this whole system
					if (consecutiveFailures > 50) {
						debugLog("Too many failures to acquire an instance => Stops the whole system")
						stop()
						Future.successful(process)
					}
					else
						Delay(10.seconds) { process }
				}
			}
	}
	
	/**
	 * Shuts down idle and/or partially used processors, if appropriate
	 * @return Whether at least one processor was stopped
	 */
	private def shutdownUnusedProcessors() = {
		// Checks whether any processes are currently idle or only partially used
		// Doesn't count stopping processors in this equation
		val now = Now.toInstant
		val idleThreshold = now - settings.idleShutdownThreshold
		val (loading, active) = processors.filterNot { _.wasRequestedToStop }.divideBy { _.phase == Serving }.toTuple
		val (remaining, idle) = active.divideBy { p => p.lastRequestTime < idleThreshold && p.isEmpty }.toTuple
		
		// Case: Some processes were idle => Stops them and reduces the target count accordingly
		if (idle.nonEmpty) {
			targetInstanceCountP.update { target => (target - idle.size - loading.size) max 0 }
			debugLog(s"Shutting down ${ idle.size } idle processors and ${ loading.size } loading processors")
			(idle.iterator ++ loading)
				.foreach { _.stop().forFailure { log(_, "Failure while stopping an idle processor") } }
			queueSizeCheckThresholdP.value = 0
			pendingTokensCheckThresholdP.value = 0
			true
		}
		// Case: No idle processes => Checks whether some have not been fully utilized for some time
		else if (remaining.size > settings.coreInstanceCount ||
			(loading.nonEmpty && remaining.size == settings.coreInstanceCount))
		{
			lazy val partialUseThreshold = now - settings.partialUseShutdownThreshold
			val partiallyUsedProcessors = remaining.filter { p =>
				p.notFullyUtilized && p.lastPendingEndTime < partialUseThreshold
			}
			// Case: A partially used processor found
			if (partiallyUsedProcessors.nonEmpty) {
				var shutdownTriggered = false
				
				// Shuts down the loading processes (we don't need more processes at this time)
				if (loading.nonEmpty) {
					debugLog(s"Shutting down ${ loading.size } loading processors (not enough demand)")
					targetInstanceCountP.update { target => (target - loading.size) max 0 }
					loading.foreach {
						_.stop().forFailure { log(_, "Failure while stopping a loading processor") }
					}
					shutdownTriggered = true
				}
				
				// There must be more than one partially used process
				// in order for this processor to be terminated
				if (partiallyUsedProcessors.hasSize > 1) {
					// Makes sure we're really above the core processor count
					// before shutting down active processes
					val shouldTerminateActive = targetInstanceCountP.mutate { target =>
						if (target > settings.coreInstanceCount)
							true -> (target - 1)
						else
							false -> target
					}
					if (shouldTerminateActive) {
						debugLog("Shutting down a partially used processor")
						// Terminates the most expensive partially used instance
						val processorToStop = partiallyUsedProcessors.maxBy { p =>
							p.instance match {
								case Some(instance) => instance.details.cost.total
								case None => 99999
							}
						}
						processorToStop.stop()
							.forFailure { log(_, "Failure while stopping a partially used processor") }
						queueSizeCheckThresholdP.value = 0
						pendingTokensCheckThresholdP.value = 0
						shutdownTriggered = true
					}
				}
				
				shutdownTriggered
			}
			else
				false
		}
		else
			false
	}
	
	/**
	 * Removes completed processes from the pool
	 * @return Currently remaining capacity (i.e. how many more processes may be started)
	 */
	private def cleanProcesses() = processorsP.updateAndGet { processors =>
		val (remaining, removed) = processors.divideBy { _.terminated }.toTuple
		if (removed.nonEmpty)
			debugLogger.foreach { log =>
				log { writer =>
					writer.println(s"${ Now.toLocalTime }: Removed ${ removed.size } completed Vast AI processes:")
					removed.foreach { p => writer.println(s"\t- ${ p.instanceId.mkString }: ${ p.vastAiState }") }
				}
			}
		remaining
	}
	
	/**
	 * Calculates the maximum context size to apply on different devices
	 * @param vram Amount of VRAM on the machine
	 * @return Maximum context size to apply
	 */
	private def contextSizeOn(vram: ByteCount) =
		modelVramRequirements.maxContextSizeOn(vram * vllmSettings.maxGpuUtil) - settings.contextSafetyMargin
		
	private def debugLog(entry: => String) = debugLogger.foreach { debugLogUsing(_, entry) }
	private def debugLogUsing(logger: KeptOpenWriter, entry: String) =
		logger { _.println(s"${ Now.toLocalTime.toStringWithSeconds }: $entry") }
	
	
	// NESTED   ---------------------------
	
	private object ReuseStoppedInstances extends InstanceReuseLogic
	{
		override def reuses: Boolean = stoppedInstanceIdsP.nonEmpty
		
		override def findReusableFrom(instances: Seq[VastAiInstance]): Option[VastAiInstance] = {
			// Finds a previously stopped instance
			val instanceToReuse = stoppedInstanceIdsP.value.findMap { id => instances.find { _.id == id } }
			// If found, reuses it and removes it from the list of stopped instances
			instanceToReuse.foreach { instance => stoppedInstanceIdsP.filterNotCurrent { _ == instance.id } }
			instanceToReuse
		}
	}
	
	/**
	 * Manages / utilizes an individual Vast AI process for request-handling
	 * @param process The utilized Vast AI process
	 */
	private class Processor(process: VastAiVllmProcess) extends Breakable with MaybeEmpty[Processor]
	{
		// ATTRIBUTES   ------------------
		
		private val started = Now.toInstant
		private var stopped = false
		private var _lastRequestTime = started
		private var _lastPendingStartTime = started
		private var _lastPendingEndTime = started
		
		/**
		 * A mutable pointer that contains statistical information about:
		 *      1. Pending requests
		 *      1. Requests being actively processed
		 */
		private val counter = Volatile(RequestCount.zero -> RequestCount.zero)
		
		/**
		 * A pointer that contains a mapping funnel for request-processing.
		 * Contains None while no funnel is available yet.
		 * May also contain a failure, if no vLLM API could be hosted.
		 * While available, contains 3 values:
		 *      1. The mapping funnel
		 *      1. Maximum context size
		 *      1. Maximum VRAM for request-use
		 */
		// Once / if a vLLM server becomes available, creates a funnel to wrap it
		private val funnelP = process.clientPointer.map { _.map { _.map { case (queue, model, maxContextSize) =>
			// Updates the last request -time now that the API is available.
			// Also, makes sure the idle-clearing process is running.
			_lastRequestTime = Now
			_lastPendingStartTime = _lastRequestTime
			_lastPendingEndTime = _lastRequestTime
			idleShutdownProcess.foreach { _.runAsync() }
			
			// Prepares a funnel for the incoming requests
			val safeMaxContextSize = maxContextSize - settings.contextSafetyMargin
			val availableVram = {
				val total = process.acceptedOffer.orElse { process.instance } match {
					case Some(instanceInfo) => instanceInfo.gpu.ram
					case None =>
						log("WARNING: No offer accepted when creating a request funnel.")
						assumedVram
				}
				// Adds a safety margin to max VRAM usage
				total * settings.maxGpuUtil - modelVramRequirements.modelSize -
					modelVramRequirements.kiloTokenCost * (settings.contextSafetyMargin.value / 1000)
			}
			debugLog(s"Starting a funnel of $safeMaxContextSize tokens / $availableVram VRAM")
			val funnel = MappingFunnel(availableVram.megas) { request: Request => request.vramConsumption.megas } {
				request =>
					// Marks the request as no longer pending
					val counterAdjust = RequestCount.unit(request.tokens)
					counter.update { case (pending, active) => (pending - counterAdjust) -> (active + counterAdjust) }
					
					// Executes the request, if possible
					val requestStarted = Now.toInstant
					val resultFuture = {
						// Case: Processor is usable => Gives it this request
						if (process.detailedState.isUsable.mayBeTrue) {
							_lastRequestTime = requestStarted
							push(request, queue, model.name, safeMaxContextSize)
						}
						// Case: The used Vast AI instance is not usable at this time
						//       => Attempts to forward the request to another processor
						else {
							debugLog(s"${ instanceId.mkString }: Redirects a request since the processor is unusable")
							request.asRetryWith(
								new IllegalStateException(s"Unusable process state: ${ process.detailedState }")) match
							{
								case Success(retry) => push(retry)
								case Failure(error) => Future.successful(RequestSendingFailed(error))
							}
						}
					}
					
					// Once the request completes, marks it as no longer active
					resultFuture.onComplete { _ =>
						counter.update { case (pending, active) => pending -> (active - counterAdjust) }
					}
					
					resultFuture
			}
			
			// Takes notice when the funnel becomes full or only partially filled
			funnel.pendingFlag.addListener { e =>
				// Case: Funnel became full
				if (e.newValue)
					_lastPendingStartTime = Now
				// Case: Funnel became partially used
				else
					_lastPendingEndTime = Now
				
				if (stopped) Detach else Continue
			}
			
			(funnel, safeMaxContextSize, availableVram)
		} } }
		
		
		// COMPUTED ---------------------
		
		def instanceId = process.instanceId
		def instance = process.instance
		
		def phase = process.detailedState.phase
		def vastAiState = process.vastAiState
		def instanceStatus = process.instanceStatus
		
		/**
		 * @return Whether this processor is capable of handling (more) requests at this time
		 */
		def usable =
			!stopped && process.detailedState.isUsable.mayBeTrue && funnelP.value.exists { _.isSuccess }
		def terminated = process.state.isFinal
		
		def maxContextSize = process.maxContextSize
		def usableContextSize: Option[TokenCount] = {
			if (stopped || process.detailedState.isUsable.isCertainlyFalse)
				None
			else
				funnel.map { _._2 }
		}
		
		def pending = counter.value._1
		def utilizationRatio = funnel match {
			case Some((funnel, _, maxVram)) => funnel.utilization / maxVram.megas
			case None => 1000000
		}
		
		def notFullyUtilized = funnel.exists { !_._1.containsPendingActions }
		
		def wasRequestedToStop = stopped
		def lastRequestTime = _lastRequestTime
		def lastPendingEndTime = _lastPendingEndTime
		
		def status = {
			val (pending, active) = counter.value
			VastAiVllmProcessorStatus(phase, instanceStatus,
				lastInstanceUpdate = process.instance match {
					case Some(instance) => instance.timestamp
					case None => started
				},
				lastInstanceStatusChange = process.lastInstanceStatusChangeTime, active = active, pending = pending,
				maxContextSize = maxContextSize.getOrElse(defaultMaxContextSize), started = started,
				lastRequestTime = _lastRequestTime, lastPendingStarted = _lastPendingStartTime,
				lastPendingEnded = _lastPendingEndTime)
		}
		
		/**
		 * @return The currently available funnel, if applicable.
		 *         None if no funnel is available at this time.
		 *
		 *         When defined, contains 3 values:
		 *         1. The usable mapping funnel
		 *         1. Maximum context size
		 *         1. Maximum VRAM for request use
		 */
		private def funnel: Option[(MappingFunnel[Request, RequestResult[BufferedOpenAiReply]], TokenCount, ByteCount)] =
			funnelP.value.flatMap { _.toOption }
		
		
		// IMPLEMENTED  ------------------
		
		override def self: Processor = this
		
		override def isEmpty: Boolean = funnel.forall { _._1.isEmpty }
		
		override def stop(): Future[Any] = {
			stopped = true
			val state = process.detailedState
			// Case: Not currently hosting an API => Requests the Vast AI process to stop
			if (state.phase != Serving)
				process.stop()
			// Case: Hosting an API
			//       => Makes sure the queued requests get resolved first, before requesting the instance to stop
			else
				funnel match {
					case Some((funnel, _, _)) => funnel.emptyFuture.flatMap { _ => process.stop() }
					case None => process.stop()
				}
		}
		
		
		// OTHER    ----------------------
		
		/**
		 * Attempts to give a request for this processor to handle
		 * @param request Request to process
		 * @return Request result future. None if this processor can't handle that request at this time.
		 */
		def tryPush(request: Request) =
			funnel
				// Makes sure the funnel can handle this request
				.filter { case (_, maxContextSize, _) =>
					!stopped && request.tokens <= maxContextSize && process.detailedState.isUsable.mayBeTrue
				}
				.map { case (funnel, _, _) =>
					// Marks the request as pending
					counter.update { case (pending, active) => (pending + RequestCount.unit(request.tokens), active) }
					// Pushes it to the funnel
					funnel.push(request)
				}
	}
	
	private class QueuedTask(request: Request)
	{
		// ATTRIBUTES   ---------------------------
		
		private val promise = Promise[Option[Processor]]()
		val future: Future[RequestResult[BufferedOpenAiReply]] = promise.future.flatMap {
			// Case: A processor became available => Gives it this request
			case Some(processor) =>
				processor.tryPush(request).getOrElse {
					log(s"The prepared processor couldn't receive the queued request of $tokens tokens")
					
					// Case: The processor couldn't receive this request (unexpected)
					//       => Attempts again with another processor (recursive)
					if (stopFlag.isSet)
						Future.successful(RequestSendingFailed(
							new IllegalStateException("This interface was stopped before this request could be handled")))
					else
						request.asRetryWith(
							new IllegalStateException("The activated processor rejected this request")) match
						{
							case Success(retry) => push(retry)
							case Failure(error) => Future.successful(RequestSendingFailed(error))
						}
				}
			// Case: No processor could handle this request => Fails
			case None =>
				val failure = {
					if (stopFlag.isSet)
						new IllegalStateException("This interface was stopped before this request could be handled")
					else
						new IllegalArgumentException(
							s"No processor was able to receive this request of $tokens tokens")
				}
				Future.successful(RequestSendingFailed(failure))
		}
		
		
		// COMPUTED ------------------------------
		
		def tokens = request.tokens
		
		
		// OTHER    ------------------------------
		
		def resolveUsing(processor: Processor) = promise.success(Some(processor))
		def fail() = promise.success(None)
	}
	
	// TODO: Possibly chain the errors
	private case class Request(params: ChatParams, tokens: TokenCount, pastRetries: Int = 0,
	                           firstError: Option[Throwable] = None)
	{
		// COMPUTED ----------------------
		
		/**
		 * @return Amount of VRAM required to execute this request
		 */
		def vramConsumption = modelVramRequirements.inOneRequest(tokens)
		
		/**
		 * @return Whether this request may still be retried
		 */
		def mayBeRetried = pastRetries < maxRetries
		
		/**
		 * Creates a copy of this request, representing another attempt
		 * @return A copy of this request, marked as a retry. Failure if too many failures were encountered.
		 */
		def asRetry = {
			if (pastRetries >= maxRetries)
				Failure(firstError.getOrElse { new IllegalStateException("Too many retries") })
			else
				Success(copy(pastRetries = pastRetries + 1))
		}
		/**
		 * @return If this request may still be retried, returns a copy marked as a retry
		 */
		def asRetryIfPossible = if (mayBeRetried) Some(copy(pastRetries = pastRetries + 1)) else None
		
		
		// OTHER    ----------------------
		
		/**
		 * Creates a copy of this request, representing another attempt
		 * @param error Error to fail with, if maximum number of retries was encountered (call-by-name)
		 * @return A copy of this request, marked as a retry. Failure if too many failures were encountered.
		 */
		def asRetryWith(error: => Throwable) = {
			if (mayBeRetried)
				Success(copy(pastRetries = pastRetries + 1, firstError = firstError.orElse(Some(error))))
			else
				Failure(firstError.getOrElse(error))
		}
		/**
		 * @param error Error to record as the first encountered error, if applicable (call-by-name)
		 * @return If this request may still be retried, returns a copy marked as a retry
		 */
		def asRetryWithIfPossible(error: => Throwable) = {
			if (mayBeRetried)
				Some(copy(pastRetries = pastRetries + 1, firstError = firstError.orElse(Some(error))))
			else
				None
		}
		
		def withTokens(tokens: TokenCount) = copy(tokens = tokens)
	}
}
