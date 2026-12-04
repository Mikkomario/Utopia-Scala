package utopia.echo.controller.vastai

import utopia.annex.model.response.{RequestFailure, RequestResult, Response}
import utopia.annex.util.RequestResultExtensions._
import utopia.echo.controller.client.VastAiApiClient
import utopia.echo.model.request.vastai.{DestroyInstance, ShowInstance, StopOrStartInstance}
import utopia.echo.model.vastai.instance.InstanceState.Stopped
import utopia.echo.model.vastai.instance.{LiveInstance, VastAiInstance}
import utopia.echo.model.vastai.process.VastAiProcessState
import utopia.echo.model.vastai.process.VastAiProcessState._
import utopia.flow.async.AsyncExtensions._
import utopia.flow.async.context.Scheduler
import utopia.flow.async.process.ShutdownReaction.SkipDelay
import utopia.flow.async.process.{Delay, Process}
import utopia.flow.event.listener.ChangeListener
import utopia.flow.event.model.ChangeResponse.{Continue, Detach}
import utopia.flow.parse.file.KeptOpenWriter
import utopia.flow.time.TimeExtensions._
import utopia.flow.time.{Duration, Now}
import utopia.flow.util.logging.Logger
import utopia.flow.util.result.TryExtensions._
import utopia.flow.view.immutable.View
import utopia.flow.view.mutable.Pointer
import utopia.flow.view.mutable.async.Volatile
import utopia.flow.view.mutable.eventful.{AssignableOnce, LockableFlag}
import utopia.flow.view.template.eventful.{Changing, Flag}

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.{Failure, Success, Try}

object VastAiProcess
{
	/**
	 * Creates a new process for managing Vast AI.
	 * Note: This process is not started automatically.
	 * @param statusUpdateInterval Interval between instance pointer / instance state updates.
	 *                             Default = 10 seconds.
	 * @param maxConsecutiveStatusCheckFailures Maximum number of consecutive GET instance request failures,
	 *                                          the instance is automatically destroyed.
	 *                                          Default = None = No limit on request failures.
	 * @param debugLogger Logging implementation for performing debug logging (optional)
	 * @param acquireInstance A function called when this process starts.
	 *                        Accepts a flag that is set to true if stop() is called for this process.
	 *                        Acquires an instance (ID) to use.
	 *                        May yield a failure, in which case this process terminates in state [[Failed]].
	 * @param shouldDestroy A function that determines whether a live instance should be destroyed.
	 *                      Should yield false in situations where the instance should only be stopped instead.
	 *                      Notice that stopped instances still incur costs.
	 *                      Default = always yield true = always destroy.
	 * @param exc Implicit execution context
	 * @param scheduler Implicit scheduler for timed events
	 * @param log Implicit logging implementation
	 * @param client Implicit Vast AI client interface
	 * @return A new process
	 */
	def apply(statusUpdateInterval: Duration = 10.seconds, maxConsecutiveStatusCheckFailures: Option[Int] = None,
	          debugLogger: Option[KeptOpenWriter] = None)
	         (acquireInstance: Flag => Future[Try[Int]])(shouldDestroy: VastAiInstance => Boolean = { _ => true })
	         (implicit exc: ExecutionContext, scheduler: Scheduler, log: Logger, client: VastAiApiClient) =
		new VastAiProcess(statusUpdateInterval, maxConsecutiveStatusCheckFailures, debugLogger)(acquireInstance)(
			shouldDestroy)
}

/**
 * Represents the process of temporarily renting and utilizing a machine / GPU.
 * This process is single-use only. Unless a failure is encountered, it will remain active until [[stop]] is called.
 * @param statusUpdateInterval Interval between instance pointer updates
 * @param maxConsecutiveStatusCheckFailures Maximum number of consecutive GET instance request failures,
 *                                          the instance is automatically destroyed.
 *                                          Default = None = No limit on request failures.
 * @param debugLogger Logging implementation for performing debug logging (optional)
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
class VastAiProcess(statusUpdateInterval: Duration = 10.seconds, maxConsecutiveStatusCheckFailures: Option[Int] = None,
                    debugLogger: Option[KeptOpenWriter] = None)
                   (acquireInstance: Flag => Future[Try[Int]])(shouldDestroy: VastAiInstance => Boolean = { _ => true })
                   (implicit exc: ExecutionContext, scheduler: Scheduler, log: Logger, client: VastAiApiClient)
	extends Process(shutdownReaction = Some(SkipDelay))
{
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
	// TODO: Specify uncertain state DL
	lazy val liveInstanceFuture =
		instancePointerFuture.mapSuccess { new LiveInstance(_, detailedStatePointer, startTime) }
		
	private val _destroyedFlag = LockableFlag()
	/**
	 * A flag that's set once/if the rented instance is destroyed.
	 * Stops changing once set, or if the instance is stopped instead of destroyed.
	 */
	val destroyedFlag = _destroyedFlag.view
	
	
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
								if (destroys) "destroying" else "stopping" } the instance #$instanceId")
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
					hurryFlag.addListener(terminateOnStop)
					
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
								// Once monitoring completes, locks the instance pointer
								debugLog("Starts monitoring the instance status")
								monitorInstance(instanceId, instanceP) {
									() => terminate(instanceState = Some(instanceP.value), forceKill = true) }
									.onComplete { result =>
										instanceP.lock()
										// Ignores failures after process completion
										if (state.isRunning && hurryFlag.isNotSet)
										    result.logWithMessage("Unexpected failure during the monitoring process")
									}
								
								// If the instance was stopped (reused), starts it
								if (instance.status.actual.value == Stopped)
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
						terminationFuture.waitForResult() match {
							case _: Response.Success[_] =>
								debugLog("Terminated")
								_stateP.value = Terminated(destroyed = destroying)
								_destroyedFlag.set()
								
							case failure: RequestFailure =>
								debugLog("Termination failed")
								_stateP.update { previousState =>
									Failed(failure.cause, previousState, Some(instanceId))
								}
						}
					case Failure(error) =>
						log(error, "Unexpected failure while waiting for instance termination")
						debugLog(s"Interrupted before termination: ${ error.getMessage }")
						_stateP.update { previousState => Failed(error, previousState, Some(instanceId)) }
				}
				// Finalizes the state
				hurryFlag.removeListener(terminateOnStop)
				_stateP.lock()
				_destroyedFlag.lock()
			
			// Case: Renting failed => Completes immediately
			case Failure(error) =>
				_stateP.value = Failed(error, Starting)
				instancePointerP.setOne(Failure(error))
				_destroyedFlag.lock()
		}
	}
	
	
	// OTHER    ------------------------------
	
	private def monitorInstance(instanceId: Int, instanceP: Pointer[VastAiInstance], previousFailures: Int = 0)
	                           (terminate: () => Unit): Future[Unit] =
	{
		// Waits for a while, then requests the latest instance status
		Delay
			.future(statusUpdateInterval) {
				// Case: Finished during the delay => Won't perform a request
				if (state.isFinal) {
					debugLog("Stops monitoring")
					Future.successful(None)
				}
				// Case: Not yet finished => Checks the instance's status
				else
					client.send(ShowInstance(instanceId, deprecationView = View { state.isFinal })).map { Some(_) }
			}
			.flatMap {
				// Case: No further monitoring was necessary
				case None => Future.unit
				
				// Case: Status successfully acquired => Updates the state & instance pointers, if appropriate
				case Some(Response.Success(instance, _, _)) =>
					instanceP.value = instance
					// Case: Should continue monitoring => Schedules the next iteration
					if (_stateP.tryUpdate { _.withInstanceStatus(instance.status) })
						monitorInstance(instanceId, instanceP)(terminate)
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
					if (maxConsecutiveStatusCheckFailures.exists { _ <= consecutiveFailures }) {
						debugLog("Too many failures => Requests termination")
						terminate()
					}
					
					// Continues monitoring until the instance is actually terminated
					monitorInstance(instanceId, instanceP, consecutiveFailures)(terminate)
			}
	}
	
	private def debugLog(entry: => String) = debugLogger.foreach { logger =>
		logger { writer =>
			val instanceStr = instanceId match {
				case Some(instanceId) => s"instance #$instanceId: "
				case None => ""
			}
			writer.println(s"${ Now.toLocalTime }: $instanceStr$entry")
		}
	}
}
