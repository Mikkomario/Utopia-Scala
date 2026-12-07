package utopia.echo.model.vastai.instance

import utopia.flow.generic.factory.SureFromModelFactory
import utopia.flow.generic.model.immutable.Model
import utopia.flow.generic.model.template.HasPropertiesLike.HasProperties
import utopia.flow.generic.model.template.ModelConvertible
import utopia.flow.generic.casting.ValueConversions._
import utopia.flow.view.template.Extender

object InstanceStatus extends SureFromModelFactory[InstanceStatus]
{
	// ATTRIBUTES   ----------------------
	
	/**
	 * A status where all values are undefined / empty
	 */
	lazy val undefined = apply(ParsedInstanceStatus.undefined, ParsedInstanceStatus.undefined,
		ParsedInstanceStatus.undefined, ParsedInstanceStatus.undefined)
	
	
	// IMPLEMENTED  ----------------------
	
	override def parseFrom(model: HasProperties): InstanceStatus = {
		def get(key: String) = model(key).string match {
			case Some(statusStr) => ParsedInstanceStatus(statusStr)
			case None => ParsedInstanceStatus.undefined
		}
		apply(get("actual_status"), get("intended_status"), get("cur_state"), get("next_state"),
			model("status_msg").getString.trim)
	}
}

/**
 * Combines information concerning an instance's status
 * @param actual Current status of the instance container
 * @param intended Intended status of the instance container (e.g. "running" or "stopped")
 * @param current Current state of the machine contract
 * @param next Next scheduled state for the machine contract
 * @param message Status message for the instance
 * @author Mikko Hilpinen
 * @since 24.02.2026, v1.5
 */
case class InstanceStatus(actual: ParsedInstanceStatus, intended: ParsedInstanceStatus,
                          current: ParsedInstanceStatus, next: ParsedInstanceStatus, message: String = "")
	extends Extender[InstanceState] with ModelConvertible
{
	// COMPUTED ---------------------------
	
	/**
	 * @return All status values included:
	 *         1. Actual
	 *         1. Current
	 *         1. Next
	 *         1. Intended
	 */
	def values = Vector(actual, current, next, intended)
	
	
	// IMPLEMENTED  -----------------------
	
	override def wrapped: InstanceState = actual.value
	
	override def toString: String = if (message.isEmpty) actual.toString else s"$actual: $message"
	
	override def toModel: Model = Model.from("actual" -> actual.toString, "current" -> current.toString,
		"intended" -> intended.toString, "next" -> next.toString, "details" -> message)
}