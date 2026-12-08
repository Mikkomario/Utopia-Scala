package utopia.echo.model.vastai.instance

import utopia.echo.model.vastai.process.VastAiProcessState
import utopia.echo.model.vastai.process.VastAiProcessState.NotStarted
import utopia.flow.async.context.Scheduler
import utopia.flow.event.model.ChangeResponse.{Continue, Detach}
import utopia.flow.time.TimeExtensions._
import utopia.flow.time.{Duration, Now}
import utopia.flow.util.logging.Logger
import utopia.flow.view.mutable.async.Volatile
import utopia.flow.view.mutable.eventful.SettableFlag
import utopia.flow.view.template.Extender
import utopia.flow.view.template.eventful.Changing

import java.time.Instant
import scala.concurrent.Future

/**
 * Represents an actively updating Vast AI instance. Has a mutating state. Read only.
 * @param instancePointer A pointer that contains the latest version / state of this instance
 * @param processStatePointer A pointer that contains the current hosting process state
 * @param processStarted When the parent Vast AI process was started
 * @param uncertainStateResolutionTimeout Maximum wait time on uncertain process states. Default = 1 minute.
 * @param created When this instance was created / first acquired
 * @author Mikko Hilpinen
 * @since 26.02.2026, v1.5
 */
class LiveInstance(val instancePointer: Changing[VastAiInstance], val processStatePointer: Changing[VastAiProcessState],
                   val processStarted: Instant, uncertainStateResolutionTimeout: Duration = 1.minutes,
                   val created: Instant = Now)
                  (implicit scheduler: Scheduler, log: Logger)
	extends Extender[VastAiInstance]
{
	// ATTRIBUTES   ---------------------
	
	private val _loadedFlag = SettableFlag.lockable()
	/**
	 * A flag that contains true once this instance has loaded and become active.
	 * May be locked in a `false` state, if the instance is destroyed or queued for destruction before it became usable.
	 */
	val loadedFlag = _loadedFlag.view
	/**
	 * A future that resolves once the instance has loaded or failed to load.
	 * Contains whether loading was successful.
	 */
	val loadedFuture = loadedFlag.finalValueFuture
	
	/**
	 * A pointer that contains the instance's current status
	 */
	lazy val statusPointer = instancePointer.lightMap { _.status }
	
	private val terminatesUncertainStates = uncertainStateResolutionTimeout.isFinite
	private val uncertainStateDlP = Volatile.lockable.empty[Instant]
	
	
	// INITIAL CODE ---------------------
	
	// If an uncertain state is entered, fails loading after a timeout
	if (terminatesUncertainStates)
		scheduler.scheduleVariable(uncertainStateDlP, executeOnJvmShutdown = true) {
			// Exception: If the "current" instance state is "running", interprets that as successful loading instead
			finalizeLoadingState(loaded = instancePointer.value.status.current.value.instanceIsUsable.isCertainlyTrue)
			Future.unit
		}
	else
		uncertainStateDlP.lock()
	
	// Updates the loaded flag
	processStatePointer.addListenerAndSimulateEvent(NotStarted) { event =>
		def continue = Continue.onlyIf(_loadedFlag.mayChange)
		event.newValue.shouldBeUsed.exact match {
			case Some(usable) =>
				// Case: Usable => Finishes loading
				if (usable) {
					finalizeLoadingState(loaded = true)
					Detach
				}
				// Case: Unusable => Checks whether to fail loading
				else
					event.newValue.mayBecomeUsable.exact match {
						case Some(mayLoad) =>
							// Case: May still become usable => Continues tracking
							if (mayLoad) {
								uncertainStateDlP.trySet(None)
								continue
							}
							// Case: Can't recover => Fails loading
							else {
								finalizeLoadingState(loaded = false)
								Detach
							}
						// Case: Uncertain => Continues tracking until a certain state or a timeout
						case None =>
							enterUncertainState()
							continue
					}
			// Case: Uncertain => Continues tracking until a certain state or a timeout
			case None =>
				enterUncertainState()
				continue
		}
	}
	
	
	// COMPUTED -------------------------
	
	/**
	 * @return The current state of this instance's managing process
	 */
	def processState = processStatePointer.value
	
	/**
	 * @return Whether the instance has completed loading
	 */
	def hasLoaded = _loadedFlag.value
	/**
	 * @return Whether the instance is still loading
	 */
	def loading = !hasLoaded
	
	
	// IMPLEMENTED  ---------------------
	
	override def wrapped: VastAiInstance = instancePointer.value
	
	
	// OTHER    -------------------------
	
	private def enterUncertainState() = {
		if (terminatesUncertainStates)
			uncertainStateDlP.tryUpdate {
				case previous: Some[Instant] => previous
				case None => Some(Now + uncertainStateResolutionTimeout)
			}
	}
	
	private def finalizeLoadingState(loaded: Boolean) = {
		if (loaded) _loadedFlag.trySet() else _loadedFlag.lock()
		uncertainStateDlP.trySetAndLock(None)
	}
}
