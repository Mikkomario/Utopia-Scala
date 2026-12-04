package utopia.flow.view.mutable.async

import utopia.flow.collection.CollectionExtensions._
import utopia.flow.collection.immutable.{Empty, Single}
import utopia.flow.collection.mutable.iterator.OptionsIterator
import utopia.flow.event.listener.ChangingStoppedListener
import utopia.flow.event.model.ChangeResponsePriority.{After, High}
import utopia.flow.event.model.Destiny.ForeverFlux
import utopia.flow.event.model.{AfterEffect, ChangeEvent, ChangeResponsePriority, Destiny}
import utopia.flow.generic.casting.ValueConversions._
import utopia.flow.generic.model.immutable.Model
import utopia.flow.util.logging.Logger
import utopia.flow.util.result.TryExtensions._
import utopia.flow.view.mutable.LoggingPointerFactory
import utopia.flow.view.mutable.eventful.EventfulPointer
import utopia.flow.view.template.eventful.{AbstractChanging, Changing, ChangingWrapper}

import scala.util.Try

object EventfulVolatile extends LoggingPointerFactory[EventfulVolatile]
{
	// IMPLEMENTED    ----------------------
	
	/**
	  * @param initialValue Initial value to assign to this pointer
	  * @param log Implicit logging implementation for handling errors thrown by assigned listeners
	  * @tparam A Type of values held within this container
	  * @return A new pointer
	  */
	override def apply[A](initialValue: A)(implicit log: Logger): EventfulVolatile[A] = new _EventfulVolatile[A](initialValue)
	
	
	// NESTED   ----------------------
	
	private class _EventfulVolatile[A](initialValue: A)(implicit log: Logger) extends EventfulVolatile[A]
	{
		// ATTRIBUTES   -----------
		
		@volatile private var _value: A = initialValue
		
		override lazy val readOnly: Changing[A] = ChangingWrapper(this)
		
		
		// IMPLEMENTED  -----------
		
		override def value: A = _value
		override def destiny: Destiny = ForeverFlux
		
		override def toString = s"Volatile.eventful(${ _value })"
		
		override protected def assignWithoutEvents(newValue: A): Unit = _value = newValue
		
		override protected def _addChangingStoppedListener(listener: => ChangingStoppedListener): Unit = ()
	}
}

/**
  * Common trait for mutable containers that are safe to use in a multithreaded environment
  * and which generate change events.
  * @author Mikko Hilpinen
  * @since 27.08.2024, v2.5
  */
abstract class EventfulVolatile[A](implicit listenerLogger: Logger)
	extends AbstractChanging[A] with Volatile[A] with EventfulPointer[A]
{
	// ATTRIBUTES   -------------------
	
	/**
	 * A pointer that contains a queue for change events that need to be processed.
	 * Also contains whether a queue-clearing process is currently running.
	 */
	private val eventQueue = Volatile[(Seq[ChangeEvent[A]], Boolean)](Empty -> false)
	
	
	// ABSTRACT -----------------------
	
	/**
	  * Assigns a new value to the handled volatile pointer or variable.
	  * Change event -generation is handled outside of this method call.
	  *
	  * This method is always called in a synchronized block.
	  *
	  * @param newValue New value. Will never match the current value.
	  */
	protected def assignWithoutEvents(newValue: A): Unit
	
	
	// IMPLEMENTED  -------------------
	
	override protected def assign(oldValue: A, newValue: A): Seq[() => Unit] = {
		// Case: Value doesn't change => No-op
		if (newValue == oldValue)
			Empty
		// Case: Value changes => Updates the value and prepares to fire a change event, if necessary
		else {
			assignWithoutEvents(newValue)
			val newEvent = ChangeEvent(oldValue, newValue)
			// Queues the event. If the queue was not being processed already, prepares to start processing
			// once this change's after-effect is called
			val wasAlreadyProcessingEvents = _queueEvent(newEvent)
			// Case: Event-processing was already active (in another thread) => Won't fire events here
			if (wasAlreadyProcessingEvents)
				Empty
			// Case: No event processing was active => Will fire events as an after-effect
			else
				Single[() => Unit](fireQueuedEvents)
		}
	}
	override def setAndQueueEvent(newValue: A): IterableOnce[AfterEffect] = viewLocked { value =>
		// Case: No change => No events
		if (value == newValue)
			Empty
		// Case: Change => Updates the current value and prepares the after-effects, if needed
		else {
			assignWithoutEvents(newValue)
			queueEvent(ChangeEvent(value, newValue))
		}
	}
	
	
	// OTHER    ---------------------
	
	/**
	 * Queues a change event and prepares an after-effect for firing it, if necessary.
	 * @param event An event to queue
	 * @return After effect for firing the effects of that event (and potentially other queued effects).
	 *         None if event-firing will be handled elsewhere.
	 *         MUST be resolved if not empty!
	 */
	protected def queueEvent(event: ChangeEvent[A]): Option[AfterEffect] = {
		// Queues the change event
		val wasProcessing = _queueEvent(event)
		// Case: Already processing events in another thread => Won't fire events here
		if (wasProcessing)
			None
		// Case: Events need to be processed => Prepares an after-effect that will fire all queued events
		else
			Some(ClearEventQueueEffect)
	}
	/**
	 * Adds a change event to the processing queue.
	 * The caller of this function must prepare queue-dispatching, if the return value indicates it.
	 * @param event Event to queue
	 * @return Whether queue-dispatching was already active.
	 *         - If true, another dispatching process MUST NOT be initiated.
	 *         - If false, another dispatching process MUST be prepared and initiated as soon as reasonably possible.
	 */
	private def _queueEvent(event: ChangeEvent[A]) = eventQueue.mutate { case (events, processing) =>
		processing -> (events :+ event, true)
	}
	
	/**
	 * Pulls the queued change events one-by-one and fires them.
	 * Resets the eventQueue's processing status (value #2) once completed.
	 */
	private def fireQueuedEvents() = OptionsIterator
		.continually {
			// Looks for the next event to fire
			eventQueue.mutate { case (events, _) =>
				val eventsIter = events.iterator
				// Case: More events => Pops the event and keeps processing status as true
				if (eventsIter.hasNext)
					Some(eventsIter.next()) -> (eventsIter.toOptimizedSeq, true)
				// Case: Out of events => Resets processing status to false
				else
					None -> (Empty, false)
			}
		}
		// Fires each event sequentially
		.foreach { event =>
			// Makes sure no errors are thrown, in order to reset the processing flag correctly
			Try { fireEvent(event) }.logWithMessage("Unexpected failure while processing a queued change event",
				Model.from("oldValue" -> event.oldValue.toString, "newValue" -> event.newValue.toString))
		}
	
	
	// NESTED   ---------------------------
	
	private object ClearEventQueueEffect extends AfterEffect
	{
		// ATTRIBUTES   -------------------
		
		override val priority: ChangeResponsePriority = High
		
		
		// IMPLEMENTED  -------------------
		
		override def trigger(): IterableOnce[AfterEffect] = {
			// Pulls and processes all queued events sequentially
			val eventsToFire = eventQueue.mutate { case (events, _) => events -> (Empty, events.nonEmpty) }
			// Case: There was nothing to process (unexpected) => No actions are needed (the processing flag was reset)
			if (eventsToFire.isEmpty)
				Empty
			else {
				try {
					// Fires all queued events, processing the after-effects of all but the last event immediately
					// While processing after events here is against the rules of Changing / event-processing,
					// we must do this in order to ensure that the events are processed in the correct order
					eventsToFire.view.dropRight(1).foreach { event =>
						// Makes sure errors are not propagated further
						Try { fireEvent(event) }.logWithMessage(
							"Unexpected failure while processing a queued change event",
							Model.from("oldValue" -> event.oldValue.toString, "newValue" -> event.newValue.toString))
					}
					
					// Forwards the after-effects of the last event as expected from a Changing instance
					// Also includes a late event that will reset the processing flag or start another iteration
					fireEventEffects(eventsToFire.last) ++ Single(ResetProcessingStatusEffect)
				}
				catch {
					// Case: Unexpected error => Makes sure the at least the processing flag is reset
					case error: Throwable =>
						eventQueue.update { case (events, _) => events -> false }
						throw error
				}
			}
		}
	}
	
	private object ResetProcessingStatusEffect extends AfterEffect
	{
		// ATTRIBUTES   -------------------
		
		override val priority: ChangeResponsePriority = After
		
		
		// IMPLEMENTED  -------------------
		
		override def trigger(): IterableOnce[AfterEffect] = eventQueue.mutate { case (events, _) =>
			// Case: Event-queue is clear => Resets the processing flag
			if (events.isEmpty)
				Empty -> (Empty, false)
			// Case: Event-queue is not clear yet => Starts another queue-clearing iteration instead
			else
				Single(ClearEventQueueEffect) -> (events, true)
		}
	}
}
