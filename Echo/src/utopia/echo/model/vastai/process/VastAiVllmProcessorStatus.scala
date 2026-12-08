package utopia.echo.model.vastai.process

import utopia.echo.model.tokenization.{RequestCount, TokenCount}
import utopia.echo.model.vastai.instance.InstanceStatus
import utopia.echo.model.vastai.process.VastAiServiceState.VastAiServicePhase
import utopia.echo.model.vastai.process.VastAiServiceState.VastAiServicePhase.Serving
import utopia.flow.generic.casting.ValueConversions._
import utopia.flow.generic.model.immutable.Model
import utopia.flow.generic.model.template.ModelConvertible
import utopia.flow.operator.ordering.CombinedOrdering
import utopia.flow.util.UncertainBoolean

import java.time.Instant

object VastAiVllmProcessorStatus
{
	// ATTRIBUTES   ----------------------
	
	implicit val ord: Ordering[VastAiVllmProcessorStatus] =
		CombinedOrdering(Ordering.by { _.phase.index }, Ordering.by { _.started })
}

/**
 * Represents the status of a single Vast AI instance -based request-processor
 * @param phase Current process phase
 * @param instanceStatus Status of the managed Vast AI instance, if applicable
 * @param lastInstanceUpdate Time when the instance state was last retrieved
 * @param lastInstanceStatusChange Time when the instance status changed the last time
 * @param active Number of requests and tokens (input + max output) currently being processed
 * @param pending Number of requests and tokens (input + max output) waiting for processing
 * @param maxContextSize Maximum context size on this instance
 * @param started Time when this process was started (i.e. when the instance was being acquired)
 * @author Mikko Hilpinen
 * @since 19.03.2026, v1.6
 */
case class VastAiVllmProcessorStatus(phase: VastAiServicePhase, instanceStatus: Option[InstanceStatus],
                                     lastInstanceUpdate: Instant, lastInstanceStatusChange: Instant,
                                     active: RequestCount, pending: RequestCount, maxContextSize: TokenCount,
                                     started: Instant, lastRequestTime: Instant, lastPendingStarted: Instant,
                                     lastPendingEnded: Instant)
	extends ModelConvertible
{
	// COMPUTED ---------------------------
	
	/**
	 * @return Whether this processor is usable in this state
	 */
	def usable: UncertainBoolean = {
		if (phase == Serving) {
			if (instanceStatus.exists { _.instanceIsUsable.isCertainlyTrue })
				true
			else if (instanceStatus.exists { _.instanceIsUsable.mayBeTrue })
				UncertainBoolean
			else
				false
		}
		else
			false
	}
	
	
	// IMPLEMENTED  -----------------------
	
	override def toModel: Model = {
		val instanceStatusTimesModel =
			Model.from("lastRead" -> lastInstanceUpdate, "lastChanged" -> lastInstanceStatusChange)
		val instanceStatusModel = instanceStatus match {
			case Some(status) => status.toModel ++ instanceStatusTimesModel
			case None => instanceStatusTimesModel
		}
		Model.from(
			"maxContext" -> maxContextSize.value, "phase" -> Model.from("name" -> phase.name, "index" -> phase.index),
			"instanceStatus" -> instanceStatusModel, "usable" -> usable,
			"requestCounts" -> Model.from("active" -> active, "pending" -> pending),
			"started" -> started, "lastRequestTime" -> lastRequestTime, "lastPendingStarted" -> lastPendingStarted,
			"lastPendingEnded" -> lastPendingEnded)
	}
}
