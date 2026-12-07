package utopia.echo.model.vastai.instance

import utopia.echo.model.vastai.instance.InstanceState.Undefined
import utopia.flow.util.StringExtensions._

object ParsedInstanceStatus
{
	// ATTRIBUTES   ------------------
	
	/**
	 * A placeholder value to use when no other information is available
	 */
	val undefined = apply(Undefined, "")
	
	
	// OTHER    ----------------------
	
	/**
	 * @param state An instance state
	 * @return Instance status based on that state
	 */
	def apply(state: InstanceState): ParsedInstanceStatus = apply(state, state.keys.head)
	
	/**
	 * @param raw An instance status as a String
	 * @return Parsed instance status
	 */
	def apply(raw: String): ParsedInstanceStatus = apply(InstanceState.forStatus(raw), raw)
}

/**
 * Used for recording an instance's status, including the value received from Vast AI
 * @param value The interpreted / parsed status value
 * @param raw The raw status value
 * @author Mikko Hilpinen
 * @since 24.02.2026, v1.5
 */
case class ParsedInstanceStatus(value: InstanceState, raw: String)
{
	override def toString: String = raw.nonEmptyOrElse(value.toString)
}