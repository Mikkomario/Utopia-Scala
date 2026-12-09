package utopia.echo.model.request.vastai

import utopia.annex.controller.ApiClient
import utopia.annex.model.request.GetRequest
import utopia.annex.model.response.RequestResult
import utopia.echo.model.vastai.instance.VastAiInstance
import utopia.flow.collection.CollectionExtensions._
import utopia.flow.generic.casting.ValueConversions._
import utopia.flow.generic.model.immutable.Model

import scala.concurrent.Future

/**
 * A request used for showing all reserved instances for the user
 * @param pageToken Token for retrieving the next page. May be returned by the previous request.
 *                  Default = empty = target first page.
 * @author Mikko Hilpinen
 * @since 25.02.2026, v1.5
 */
case class ShowInstances(pageToken: String = "") extends GetRequest[(Seq[VastAiInstance], String)]
{
	// ATTRIBUTES   ------------------------
	
	override val path: String = "v1/instances"
	override val pathParams: Model =
		if (pageToken.isEmpty) Model.empty else Model.from("after_token" -> pageToken)
	override val deprecated: Boolean = false
	
	
	// IMPLEMENTED  ------------------------
	
	override def send(prepared: ApiClient.PreparedRequest): Future[RequestResult[(Seq[VastAiInstance], String)]] =
		prepared.parseValue { body =>
			def nextToken = body("next_token").getString
			body.getModelOrVector match {
				case Left(body) =>
					body.tryGet("instances") { _.tryParseModelsWith(VastAiInstance) }.map { _ -> nextToken }
				case Right(values) =>
					values.tryMapAll { _.tryModel.flatMap(VastAiInstance.apply) }.map { _ -> nextToken }
			}
		}
}
