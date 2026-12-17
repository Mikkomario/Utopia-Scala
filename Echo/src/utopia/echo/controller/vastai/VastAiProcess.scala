package utopia.echo.controller.vastai

import utopia.annex.model.response.{RequestFailure, RequestResult, Response}
import utopia.annex.util.RequestResultExtensions._
import utopia.echo.controller.client.VastAiApiClient
import utopia.echo.model.request.vastai.{DestroyInstance, ShowInstance, StopOrStartInstance}
import utopia.echo.model.vastai.instance.InstanceState.Stopped
import utopia.echo.model.vastai.instance.{LiveInstance, VastAiInstance}
import utopia.echo.model.vastai.process.VastAiProcessState
import utopia.echo.model.vastai.process.VastAiProcessState._
import utopia.echo.model.vastai.settings.VastAiProcessSettings
import utopia.echo.model.vastai.settings.VastAiProcessSettings.VastAiProcessSettingsWrapper
import utopia.flow.async.AsyncExtensions._
import utopia.flow.async.context.Scheduler
import utopia.flow.async.process.ShutdownReaction.SkipDelay
import utopia.flow.async.process.{Delay, Process}
import utopia.flow.event.listener.ChangeListener
import utopia.flow.event.model.ChangeResponse.{Continue, Detach}
import utopia.flow.generic.casting.ValueConversions._
import utopia.flow.generic.model.immutable.Model
import utopia.flow.time.Now
import utopia.flow.time.TimeExtensions._
import utopia.flow.util.logging.Logger
import utopia.flow.util.result.TryExtensions._
import utopia.flow.view.immutable.View
import utopia.flow.view.mutable.Pointer
import utopia.flow.view.mutable.async.Volatile
import utopia.flow.view.mutable.eventful.{AssignableOnce, LockableFlag}
import utopia.flow.view.template.eventful.{Changing, Flag}

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.language.implicitConversions
import scala.util.{Failure, Success, Try}

object VastAiProcess
{
	// IMPLICIT ----------------------------
	
	implicit def objectAsFactory(o: VastAiProcess.type)(implicit log: Logger): VastAiProcessFactory =
		o.withSettings(VastAiProcessSettings.default)
		
	
	// OTHER    ---------------------------
	
	/**
	 * @param settings Settings to apply
	 * @return A factory for constructing new process instances
	 */
	def withSettings(settings: VastAiProcessSettings) = VastAiProcessFactory(settings)
			
	
	// NESTED   ---------------------------
	
	case class VastAiProcessFactory(settings: VastAiProcessSettings,
	                                shouldDestroy: VastAiInstance => Boolean = { _ => true },
	                                startImmediately: Boolean = false)
		extends VastAiProcessSettingsWrapper[VastAiProcessFactory]
	{
		// COMPUTED -----------------------
		
		/**
		 * @return A copy of this factory that starts created processes immediately
		 */
		def started = copy(startImmediately = true)
		
		
		// IMPLEMENTED  -------------------
		
		override def processSettings: VastAiProcessSettings = settings
		override def withSettings(settings: VastAiProcessSettings): VastAiProcessFactory = copy(settings = settings)
		
		
		// OTHER    -----------------------
		
		/**
		 * Determines the logic for whether rented instances should be destroyed or stopped
		 * @param shouldDestroy A function that receives an instance state at the time of termination and yields
		 *                      whether that instance should be destroyed.
		 *                      If yields false, the instance will be stopped instead.
		 *                      Notice that stopped instances still incur costs.
		 * @return A copy of this factory applying the specified destruction logic.
		 */
		def withDestructionLogic(shouldDestroy: VastAiInstance => Boolean): VastAiProcessFactory =
			copy(shouldDestroy = shouldDestroy)
		
		/**
		 * Creates a new Vast AI process (not started unless [[startImmediately]] has been set)
		 * @param acquireInstance A function called when this process starts.
		 *                        Accepts a flag that is set to true if stop() is called for this process.
		 *                        Yields the ID of the instance to use.
		 *                        May yield a failure, in which case this process terminates in state [[Failed]].
		 * @param exc Implicit execution context
		 * @param scheduler Implicit scheduler
		 * @param client Implicit Vast AI API client
		 * @return A new Vast AI process
		 */
		def apply(acquireInstance: Flag => Future[Try[Int]])
		         (implicit exc: ExecutionContext, scheduler: Scheduler, client: VastAiApiClient) =
		{
			val process = new VastAiProcess(settings)(acquireInstance)(shouldDestroy)(exc, scheduler, client)
			if (startImmediately)
				process.runAsync()
			process
		}
	}
}

/**
 * Represents the process of temporarily renting and utilizing a machine / GPU.
 * This process is single-use only. Unless a failure is encountered, it will remain active until [[stop]] is called.
 * @param settings Settings that determine how this process is run
 * @param acquireInstance A function called when this process starts.
 *                        Accepts a flag that is set to true if [[stop]] is called for this process.
 *                        Yields the ID of the instance to use.
 *                        May yield a failure, in which case this process terminates in state [[Failed]].
 * @param shouldDestroy A function that determines whether a live instance should be destroyed.
 *                      Should yield false in situations where the instance should only be stopped instead.
 *                      Notice that stopped instances still incur costs.
 *                      Default = always yield true = always destroy.
 * @author Mikko Hilpinen
 * @since 25.02.2026, v1.5
 */
class VastAiProcess(settings: VastAiProcessSettings)
                   (acquireInstance: Flag => Future[Try[Int]])(shouldDestroy: VastAiInstance => Boolean = { _ => true })
                   (implicit exc: ExecutionContext, scheduler: Scheduler, client: VastAiApiClient)
	extends Process(shutdownReaction = Some(SkipDelay))(exc, settings.log)
{
	import settings.log
	
	// ATTRIBUTES   -------------------------
	
	override protected val isRestartable: Boolean = true
	/**
	 * Contains a timestamp of when this process was/is started.
	 * Mutated exactly once.
	 */
	private var startTime = Now.toInstant
	
	private val _stateP = Volatile.lockable[VastAiProcessState](NotStarted)
	/**
	 * A pointer that contains the [[VastAiProcessState]] of this process
	 */
	val detailedStatePointer = _stateP.readOnly
	/**
	 * A pointer that contains the current (actual) state of the rented instance.
	 * Contains None while no instance is available.
	 */
	lazy val instanceStatePointer = _stateP.map { _.instanceStatus.map { _.actual.value } }
	
	private val instanceIdFutureP = AssignableOnce[Future[Try[Int]]]()
	private val instancePointerP = AssignableOnce[Try[Changing[VastAiInstance]]]()
	
	/**
	 * A future that resolves into the ID of the utilized instance. Yields a failure if no instance could be acquired.
	 */
	lazy val instanceIdFuture = instanceIdFutureP.future.flatten
	/**
	 * A future that resolves into a pointer that contains the latest instance state.
	 * Yields a failure if no instance could be acquired,
	 * or if [[stop]] was called while the instance was being acquired.
	 */
	val instancePointerFuture = instancePointerP.future
	/**
	 * A future that resolves into a regularly updated instance once it becomes available.
	 * Yields a failure if no instance could be acquired,
	 * or if [[stop]] was called while the instance was being acquired.
	 */
	lazy val liveInstanceFuture = instancePointerFuture.mapSuccess {
		new LiveInstance(_, detailedStatePointer, startTime, settings.uncertainStatusTimeout)
	}
		
	private val _destroyedFlag = LockableFlag()
	/**
	 * A flag that's set once/if the rented instance is destroyed.
	 * Stops changing once set, or if the instance is stopped instead of destroyed.
	 */
	val destroyedFlag = _destroyedFlag.view
	
	private val _lastStatusChangeTimeP = Volatile.lockable(Now.toInstant)
	/**
	 * A pointer that contains a timestamp of the latest instance status update
	 */
	val lastStatusChangeTimePointer = _lastStatusChangeTimeP.readOnly
	
	/**
	 * Counts the number of consecutive instance status checks where the status was not uncertain.
	 * Stops debug-logging status updates after 3 consecutive successes.
	 */
	private var successfulConsecutiveInstanceStatusChecks = 0
	
	
	// INITIAL CODE -------------------------
	
	registerToStopOnceJVMCloses()
	
	
	// COMPUTED -----------------------------
	
	/**
	 * @return ID of the managed instance.
	 *         None if no instance is or was managed.
	 */
	def instanceId = instanceIdFutureP.value.flatMap { _.currentResult.flatMap { _.toOption } }
	/**
	 * @return The latest Vast AI instance state.
	 *         None if no instance has been acquired at this point.
	 */
	def instance = instancePointerP.value.flatMap { _.toOption.map { _.value } }
	
	/**
	 * @return The current detailed state of this process
	 */
	def detailedState = detailedStatePointer.value
	
	/**
	 * @return Time when the instance status changed the last time
	 */
	def lastStatusChangeTime = _lastStatusChangeTimeP.value
	
	private def debugStatusStr = {
		val now = Now.toInstant
		val instanceStr = instance match {
			case Some(instance) =>
				val changeTime = _lastStatusChangeTimeP.value
				s"${ instance.status } since ${ changeTime.toLocalTime.toStringWithSeconds } (${
					(now - changeTime).description })"
			case None => "no instance"
		}
		s"- State: $detailedState\n- Instance: $instanceStr\n- Runtime: ${ (now - startTime).description }"
	}
	
	
	// IMPLEMENTED  -------------------------
	
	override protected def runOnce(): Unit = {
		debugLog("Vast AI process starting")
		startTime = Now
		// Acquires a new instance (blocks extensively)
		_stateP.value = Starting
		instanceIdFutureP.setOne(acquireInstance(hurryFlag)).waitForResult() match {
			case Success(instanceId) =>
				debugLog(s"Instance #$instanceId selected")
				// Prepares to terminate the contract once this process completes or is requested to stop,
				// or if the instance becomes inaccessible
				val terminationStartPromise = Promise[(Boolean, Future[RequestResult[_]])]()
				def terminationRequested = terminationStartPromise.isCompleted
				def terminate(instanceState: => Option[VastAiInstance] = None, forceKill: Boolean = false): Unit =
					this.synchronized {
						if (!terminationRequested) {
							val destroys = forceKill || instanceState.orElse(instance).forall(shouldDestroy)
							debugLog(s"Terminating the Vast AI process and ${
								if (destroys) "destroying" else "stopping" } the instance #$instanceId.\n$debugStatusStr")
							val resultFuture = client.send(
								if (destroys) DestroyInstance(instanceId) else StopOrStartInstance(instanceId).stop)
							terminationStartPromise.success(destroys -> resultFuture)
							_stateP.update { previous => Stopping(previous.instanceStatus, destroying = destroys) }
						}
					}
				val terminateOnStop = ChangeListener[Boolean] { e =>
					if (e.newValue) {
						debugLog(s"$instanceId: Terminates instance after requested to stop")
						terminate()
						Detach
					}
					else
						Continue
				}
				
				// Case: Already requested to stop => Destroys or stops the instance immediately
				if (shouldHurry) {
					debugLog(s"$instanceId: This process was requested to stop before the instance was acquired")
					terminate(forceKill = true)
					instancePointerP.setOne(Failure(
						new IllegalStateException("Requested to stop before the instance was acquired")))
				}
				else {
					// Prepares to terminate this contract if this process is requested to stop
					hurryFlag.addListenerAndSimulateEvent(false)(terminateOnStop)
					
					// Sets up the instance in the background
					// Attempts to retrieve the instance multiple times, in case of {"instances": null} result
					debugLog(s"Requests initial instance #$instanceId information")
					val terminationRequestedView = View { terminationRequested }
					client.send(ShowInstance(instanceId, deprecationView = terminationRequestedView))
						.forResult {
							// Case: Instance acquired => Prepares it for use and starts monitoring it
							case Response.Success(instance, _, _) =>
								debugLog(s"Initial instance #$instanceId version loaded")
								val instanceP = Volatile.lockable(instance)
								instancePointerP.setOne(Success(instanceP.readOnly))
								_stateP.update { previousState =>
									if (terminationRequested)
										previousState.withInstanceStatus(instance.status)
									else
										Running(instance.status)
								}
								_lastStatusChangeTimeP.trySet(Now)
								// Once monitoring completes, locks the instance pointer
								debugLog("Starts monitoring the instance status")
								monitorInstance(instanceId, instanceP, loading = true) {
									() => terminate(instanceState = Some(instanceP.value), forceKill = true) }
									.onComplete { result =>
										instanceP.lock()
										_lastStatusChangeTimeP.lock()
										// Ignores failures after process completion
										if (state.isRunning && hurryFlag.isNotSet)
										    result.logWithMessage("Unexpected failure during the monitoring process")
									}
								
								// If the instance was stopped (reused), starts it
								if (instance.status.actual.value == Stopped) {
									debugLog(s"The instance was stopped. Requests it to start.\n$debugStatusStr")
									client.send(StopOrStartInstance(instance.id)
										.deprecatingIf(terminationRequestedView).start)
										.forResult {
											case _: Response.Success[Unit] =>
												debugLog("Requested the instance to start")
											// Case: Failed to request the instance to start => Terminates this process
											case failure: RequestFailure =>
												log(failure.cause, "Failed to start the instance")
												debugLog("Failed to start a reused instance => Terminates")
												terminate(instanceState = Some(instanceP.value), forceKill = true)
										}
								}
								
							// Case: Failed to acquire the initial instance => Proceeds to destroy the instance
							case failure: RequestFailure =>
								debugLog(s"Failed to acquire the initial instance #$instanceId version")
								instancePointerP.setOne(failure.toFailure)
								terminate(forceKill = true)
						}
				}
				
				// Waits for the contract to terminate
				debugLog("Waiting until terminated...")
				terminationStartPromise.future.waitFor() match {
					case Success((destroying, terminationFuture)) =>
						debugLog("Termination initiated. Waiting for completion...")
						terminationFuture.waitForResult(15.minutes) match {
							case _: Response.Success[_] =>
								_stateP.value = Terminated(destroyed = destroying)
								_destroyedFlag.set()
								debugLog(s"Terminated\n$debugStatusStr")
								
							case failure: RequestFailure =>
								_stateP.update { previousState =>
									Failed(failure.cause, previousState, Some(instanceId))
								}
								debugLog(s"Termination failed\n$debugStatusStr")
						}
					case Failure(error) =>
						_stateP.update { previousState => Failed(error, previousState, Some(instanceId)) }
						log(error, "Unexpected failure while waiting for instance termination")
						debugLog(s"Interrupted before termination: ${ error.getMessage }\n$debugStatusStr")
				}
				// Finalizes the state
				hurryFlag.removeListener(terminateOnStop)
				_stateP.lock()
				_destroyedFlag.lock()
				_lastStatusChangeTimeP.lock()
			
			// Case: Renting failed => Completes immediately
			case Failure(error) =>
				_stateP.value = Failed(error, Starting)
				instancePointerP.setOne(Failure(error))
				_destroyedFlag.lock()
				_lastStatusChangeTimeP.lock()
		}
	}
	
	
	// OTHER    ------------------------------
	
	private def monitorInstance(instanceId: Int, instanceP: Pointer[VastAiInstance], previousFailures: Int = 0,
	                            loading: Boolean)
	                           (terminate: () => Unit): Future[Unit] =
	{
		val rawResponseP = Volatile(Model.empty)
		// Waits for a while, then requests the latest instance status
		Delay
			.future(if (loading) settings.statusCheckIntervalDuringLoading else settings.statusCheckIntervalDuringRunning) {
				// Case: Finished during the delay => Won't perform a request
				if (state.isFinal) {
					debugLog("Stops monitoring")
					Future.successful(None)
				}
				// Case: Not yet finished => Checks the instance's status
				else {
					if (successfulConsecutiveInstanceStatusChecks < 3)
						debugLog("Pulling instance status")
					val requestDeprecates = Now.toInstant + 30.seconds
					client
						.send(ShowInstance.updatingInputPointer(instanceId, rawResponseP,
							deprecationView = View { state.isFinal || requestDeprecates.isPast }))
						.map { Some(_) }
				}
			}
			.flatMap {
				// Case: No further monitoring was necessary
				case None => Future.unit
				
				// Case: Status successfully acquired => Updates the state & instance pointers, if appropriate
				case Some(Response.Success(instance, _, _)) =>
					val previousInstanceState = instanceP.getAndSet(instance)
					val currentStatus = instance.status
					val statePointerWasUpdated = _stateP.tryUpdate { _.withInstanceStatus(currentStatus) }
					
					if (previousInstanceState.status != currentStatus)
						_lastStatusChangeTimeP.trySet(Now)
					
					// Logs, if needed
					if (currentStatus.values.exists { status => status.value.instanceIsUsable.isUncertain }) {
						successfulConsecutiveInstanceStatusChecks = 0
						log("Received an uncertain instance status", Model.from(
							"instanceId" -> instanceId, "input" -> rawResponseP.value, "parsed" -> currentStatus))
					}
					else {
						successfulConsecutiveInstanceStatusChecks += 1
						if (successfulConsecutiveInstanceStatusChecks <= 3)
							debugLog(s"Instance status received ($successfulConsecutiveInstanceStatusChecks). Now: $currentStatus")
					}
					if (previousInstanceState.status.actual != currentStatus.actual)
						debugLog(s"Instance status updated from ${ previousInstanceState.status.actual } to ${
							currentStatus.actual }")
					
					// Case: Should continue monitoring => Schedules the next iteration
					if (statePointerWasUpdated)
						monitorInstance(instanceId, instanceP,
							loading = loading && currentStatus.actual.value.instanceMayBecomeUsable.mayBeTrue)(
							terminate)
					// Case: Terminated => Finishes this loop
					else {
						debugLog("Terminated => Finishes monitoring")
						Future.unit
					}
				
				// Case: Request failed => Checks how many consecutive failures there has been
				case _ =>
					val consecutiveFailures = previousFailures + 1
					debugLog(s"Instance check failed (#$consecutiveFailures)")
					// Case: Too many consecutive failures => Requests termination
					if (settings.maxStatusCheckFailures.exists { _ <= consecutiveFailures }) {
						debugLog("Too many failures => Requests termination")
						terminate()
					}
					
					// Continues monitoring until the instance is actually terminated
					monitorInstance(instanceId, instanceP, consecutiveFailures, loading)(terminate)
			}
	}
	
	private def debugLog(entry: => String) = settings.debugLogger.foreach { logger =>
		logger { writer =>
			val instanceStr = instanceId match {
				case Some(instanceId) => s"instance #$instanceId: "
				case None => ""
			}
			writer.println(s"${ Now.toLocalTime.toStringWithSeconds }: $instanceStr$entry")
		}
	}
}
