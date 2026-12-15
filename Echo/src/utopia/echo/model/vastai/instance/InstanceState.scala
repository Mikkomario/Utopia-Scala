package utopia.echo.model.vastai.instance

import utopia.flow.collection.immutable.{Pair, Single}
import utopia.flow.util.UncertainBoolean

/**
 * An enumeration for different instance states
 * @author Mikko Hilpinen
 * @since 24.02.2026, v1.5
 */
sealed trait InstanceState
{
	/**
	 * @return Keys used for this status by Vast AI. Lower case.
	 */
	def keys: Seq[String]
	
	/**
	 * @return Whether the instance is (technically) usable in this state.
	 */
	def instanceIsUsable: UncertainBoolean
	/**
	 * @return Whether the instance should be continued to be used in this state.
	 *         False if the instance is unusable OR if the instance may become unusable in the near future.
	 */
	def instanceShouldBeUsed: UncertainBoolean
	/**
	 * @return Whether the instance may enter Active state from here.
	 */
	def instanceMayBecomeUsable: UncertainBoolean
}

object InstanceState
{
	// ATTRIBUTES   ---------------------
	
	/**
	 * Known instance states
	 */
	val knownValues = Vector[InstanceState](Loading, Active, Stopped, Disconnected, Restarting)
	
	
	// OTHER    -------------------------
	
	/**
	 * @param status An instance status string
	 * @return Instance state that matches that status string
	 */
	def forStatus(status: String) = {
		// Case: No information => Undefined
		if (status.isEmpty)
			Undefined
		else {
			val lower = status.toLowerCase
			knownValues.find { _.keys.contains(lower) }.getOrElse { Unknown(lower) }
		}
	}
	
	
	// VALUES   -------------------------
	
	/**
	 * State while the instance is being set up
	 */
	case object Loading extends InstanceState
	{
		override val keys: Seq[String] = Vector("loading", "creating", "created")
		override val instanceIsUsable: UncertainBoolean = false
		override val instanceShouldBeUsed: UncertainBoolean = false
		override val instanceMayBecomeUsable: UncertainBoolean = true
	}
	/**
	 * State when the instance is usable
	 */
	case object Active extends InstanceState
	{
		override val keys: Seq[String] = Vector("running", "open", "connect")
		override val instanceIsUsable: UncertainBoolean = true
		override val instanceShouldBeUsed: UncertainBoolean = true
		override val instanceMayBecomeUsable: UncertainBoolean = true
	}
	/**
	 * State once the instance has been stopped / deactivated. Still preserves data & incurs costs.
	 */
	case object Stopped extends InstanceState
	{
		override val keys: Seq[String] = Vector("stopped", "inactive", "exited")
		override val instanceIsUsable: UncertainBoolean = false
		override val instanceShouldBeUsed: UncertainBoolean = false
		override val instanceMayBecomeUsable: UncertainBoolean = UncertainBoolean
	}
	
	/**
	 * State when an instance has lost connection to Vast AI. Indicative of a failure state.
	 */
	case object Disconnected extends InstanceState
	{
		override val keys: Seq[String] = Pair("offline", "connecting")
		override val instanceIsUsable: UncertainBoolean = false
		override val instanceShouldBeUsed: UncertainBoolean = false
		override val instanceMayBecomeUsable: UncertainBoolean = false
	}
	
	/**
	 * State when an instance is rebooting or recycling.
	 */
	case object Restarting extends InstanceState
	{
		override val keys: Seq[String] = Vector("scheduling", "rebooting", "recycling")
		override val instanceIsUsable: UncertainBoolean = UncertainBoolean
		override val instanceShouldBeUsed: UncertainBoolean = false
		override val instanceMayBecomeUsable: UncertainBoolean = UncertainBoolean
	}
	
	/**
	 * Status used for covering status keys that are not included in known values.
	 * @param status An unrecognized status key
	 */
	case class Unknown(status: String) extends InstanceState
	{
		override val instanceIsUsable: UncertainBoolean = UncertainBoolean
		override val instanceShouldBeUsed: UncertainBoolean = UncertainBoolean
		override val instanceMayBecomeUsable: UncertainBoolean = UncertainBoolean
		
		override def keys: Seq[String] = Single(status)
	}
	
	/**
	 * Status used when no information is received
	 */
	case object Undefined extends InstanceState
	{
		override val keys: Seq[String] = Single("")
		override val instanceIsUsable: UncertainBoolean = UncertainBoolean
		override val instanceShouldBeUsed: UncertainBoolean = UncertainBoolean
		override val instanceMayBecomeUsable: UncertainBoolean = UncertainBoolean
	}
}