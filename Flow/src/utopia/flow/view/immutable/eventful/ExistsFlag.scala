package utopia.flow.view.immutable.eventful

import utopia.flow.collection.immutable.{Empty, Single}
import utopia.flow.event.listener.{ChangeListener, ChangingStoppedListener}
import utopia.flow.event.model.ChangeResponse.Continue
import utopia.flow.event.model.{ChangeEvent, ChangeResponse, ChangeResponsePriority, Destiny}
import utopia.flow.util.logging.Logger
import utopia.flow.view.immutable.View
import utopia.flow.view.mutable.async.Volatile
import utopia.flow.view.template.eventful.{Changing, Flag}

object ExistsFlag
{
	/**
	 * @param source A pointer
	 * @param predicate A predicate applied to the other pointer's value. Should be cheap to compute.
	 * @tparam A Type of the values in the specified pointer
	 * @return A flag that contains true while the specified pointer's value matches the specified predicate.
	 */
	def apply[A](source: Changing[A])(predicate: A => Boolean): Flag = source.fixedValue match {
		case Some(fixed) =>
			if (predicate(fixed))
				AlwaysTrue
			else
				AlwaysFalse
		
		case None => new ExistsFlag[A](source)(predicate)
	}
}

/**
 * A flag that observes whether a predicate holds true for another pointer's value.
 * Doesn't construct a new pointer, but instead works as a direct interface to the targeted pointer.
 * Doesn't cache any values. Assumes that the applied predicate is cheap to compute.
 * @param source The listened item
 * @param predicate A function that tests the tracked pointer's value
 * @author Mikko Hilpinen
 * @since 17.12.2026, v2.9
 */
class ExistsFlag[A](source: Changing[A])(predicate: A => Boolean) extends Flag
{
	// ATTRIBUTES   -----------------------
	
	/**
	 * A pointer that contains a map of all registered change listeners, grouped by priority.
	 * While this is non-empty, IsEmptyListener should remain attached.
	 */
	private val listenersP = Volatile[Map[ChangeResponsePriority, Seq[ChangeListener[Boolean]]]](
		ChangeResponsePriority.descending.iterator.map { _ -> Empty }.toMap)
	
	
	// IMPLEMENTED  -----------------------
	
	override implicit def listenerLogger: Logger = source.listenerLogger
	
	override def readOnly: Changing[Boolean] = this
	
	override def value: Boolean = predicate(source.value)
	override def destiny: Destiny = source.destiny
	
	override def hasListeners: Boolean = listenersP.value.iterator.exists { _._2.nonEmpty }
	override def numberOfListeners: Int = listenersP.value.iterator.map { _._2.size }.sum
	
	// Synchronizes in order to secure correct ordering
	override protected def _addListenerOfPriority(priority: ChangeResponsePriority,
	                                              lazyListener: View[ChangeListener[Boolean]]): Unit =
		this.synchronized {
			// Registers the listener. Registers IsEmptyListener on the first listener.
			val shouldStartListening = listenersP.mutate { listeners =>
				val listener = lazyListener.value
				val existing = listeners(priority)
				val newListeners = {
					if (existing.isEmpty)
						listeners + (priority -> Single(listener))
					else if (existing.contains(listener))
						listeners
					else
						listeners + (priority -> (existing :+ listener))
				}
				listeners.valuesIterator.forall { _.isEmpty } -> newListeners
			}
			if (shouldStartListening)
				source.addListener(ResultListener)
		}
	// Synchronizes in order to secure correct ordering
	override def removeListener(changeListener: Any): Unit = this.synchronized {
		// Removes the listener. Also removes IsEmptyListener if the last listener was removed.
		val remainingListeners =
			listenersP.updateAndGet { _.view.mapValues { _.filterNot { _ == changeListener } }.toMap }
		if (remainingListeners.valuesIterator.forall { _.isEmpty })
			source.removeListener(ResultListener)
	}
	
	override protected def _addChangingStoppedListener(listener: => ChangingStoppedListener): Unit =
		source.addChangingStoppedListener(listener)
	
	override def lockWhile[B](operation: => B): B = source.lockWhile(operation)
	
	
	// NESTED   --------------------------
	
	private object ResultListener extends ChangeListener[A]
	{
		// ATTRIBUTES   ------------------
		
		private val baseResponse = Continue.onlyIf(hasListeners)
		
		
		// IMPLEMENTED  ------------------
		
		override def onChangeEvent(event: ChangeEvent[A]): ChangeResponse = {
			// Converts the original event into a result event
			val resultEvent = event.map(predicate)
			// Only fires actual changes in the result state
			// Case: Actual change => Fires the change event as after-effects to the original change
			if (resultEvent.values.isAsymmetric)
				baseResponse.andAll(Changing.prepareFireEventEffects(View.fixed(resultEvent)) { listenersP.value(_) } {
					(priority, listener) =>
						// Doesn't trigger this listener's removal, even if no listeners remain
						// (That should be handled by change responses.
						//  Also, it's better to err in the side of caution here.)
						listenersP.update { listeners =>
							listeners + (priority -> listeners(priority).filterNot { _ == listener })
						}
				})
			// Case: No change in the result state => Continues
			else
				baseResponse
		}
	}
}
