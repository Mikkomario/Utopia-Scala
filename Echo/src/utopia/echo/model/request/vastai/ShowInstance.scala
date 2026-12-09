package utopia.echo.model.request.vastai

import utopia.annex.controller.ApiClient
import utopia.annex.model.request.GetRequest
import utopia.annex.model.response.RequestResult
import utopia.echo.model.vastai.instance.VastAiInstance
import utopia.flow.generic.factory.FromModelFactory
import utopia.flow.generic.model.immutable.Model
import utopia.flow.generic.model.template.HasPropertiesLike.HasProperties
import utopia.flow.view.immutable.View
import utopia.flow.view.immutable.eventful.AlwaysFalse
import utopia.flow.view.mutable.Pointer

import scala.concurrent.Future
import scala.util.{Failure, Success, Try}

object ShowInstance
{
	// OTHER    ------------------------
	
	/**
	 * Creates a request that stores the received input model into a pointer before parsing it.
	 * @param instanceId ID of the targeted Vast AI instance
	 * @param inputPointer A pointer that will receive the input model from the response
	 * @param deprecationView A view that contains true if this request should be retracted. Default = always false.
	 * @return A new request
	 */
	def updatingInputPointer(instanceId: Int, inputPointer: Pointer[Model],
	                         deprecationView: View[Boolean] = AlwaysFalse): ShowInstance =
		new ShowInstanceUpdatingInputPointer(instanceId, inputPointer, deprecationView)
	
	/**
	 * Creates a request
	 * @param instanceId ID of the targeted Vast AI instance
	 * @param deprecationView A view that contains true if this request should be retracted. Default = always false.
	 * @return A new request
	 */
	def apply(instanceId: Int, deprecationView: View[Boolean] = AlwaysFalse): ShowInstance =
		new _ShowInstance(instanceId, deprecationView)
	
	
	// NESTED   ------------------------
	
	private class _ShowInstance(instanceId: Int, deprecationView: View[Boolean])
		extends ShowInstance(instanceId, deprecationView)
	{
		// IMPLEMENTED  ---------------------
		
		override def send(prepared: ApiClient.PreparedRequest): Future[RequestResult[VastAiInstance]] =
			prepared.getOne(ShowInstanceResponseParser)
	}
	
	private class ShowInstanceUpdatingInputPointer(instanceId: Int, inputP: Pointer[Model],
	                                               deprecationView: View[Boolean])
		extends ShowInstance(instanceId, deprecationView)
	{
		override def send(prepared: ApiClient.PreparedRequest): Future[RequestResult[VastAiInstance]] =
			prepared.parseValue {
				_.tryModel match {
					case Success(model) =>
						inputP.value = model
						ShowInstanceResponseParser(model)
					
					case Failure(error) => Failure(error)
				}
			}
	}
	
	private object ShowInstanceResponseParser extends FromModelFactory[VastAiInstance]
	{
		override def apply(model: HasProperties): Try[VastAiInstance] = {
			val readModel = model("instances", "instance").model.getOrElse(model)
			VastAiInstance(readModel)
		}
	}
}

/**
 * Shows information concerning a rented instance / machine / active contract
 * @param instanceId ID of the targeted instance
 * @param deprecationView A view that contains true if this request should be retracted. Default = always false.
 * @author Mikko Hilpinen
 * @since 24.02.2026, v1.5
 */
abstract class ShowInstance(instanceId: Int, deprecationView: View[Boolean] = AlwaysFalse)
	extends GetRequest[VastAiInstance]
{
	// ATTRIBUTES   ----------------------
	
	override val path: String = s"v0/instances/$instanceId"
	override val pathParams: Model = Model.empty
	
	
	// IMPLEMENTED  ---------------------
	
	override def deprecated: Boolean = deprecationView.value
}
