package utopia.echo.controller.client

import utopia.access.model.Headers
import utopia.annex.controller.ApiClient
import utopia.annex.controller.ApiClient.TooManyRequestsRetrySettings
import utopia.annex.model.response.{RequestFailure, RequestResult, Response}
import utopia.annex.util.RequestResultExtensions._
import utopia.disciple.controller.parse.ResponseParser
import utopia.disciple.controller.{Gateway, RequestRateLimiter}
import utopia.disciple.model.request.{HttpEntityConvertible, StringBody}
import utopia.echo.model.request.vastai.ShowInstances
import utopia.echo.model.vastai.instance.VastAiInstance
import utopia.flow.async.AsyncExtensions._
import utopia.flow.async.TryFuture
import utopia.flow.async.context.{Scheduler, TwoThreadBuffer}
import utopia.flow.collection.immutable.Single
import utopia.flow.collection.immutable.range.Span
import utopia.flow.generic.model.immutable.Value
import utopia.flow.parse.json.JsonParser
import utopia.flow.time.TimeExtensions._
import utopia.flow.util.logging.Logger
import utopia.flow.util.result.TryCatch
import utopia.flow.view.mutable.eventful.MayBeAssignedOnce

import scala.concurrent.{ExecutionContext, Future}

/**
 * An API client used for connecting Vast AI
 * @param gateway Utilized [[Gateway]] instance
 * @param apiKey API key used for authorizing requests
 * @author Mikko Hilpinen
 * @since 25.02.2026, v1.5
 */
class VastAiApiClient(override protected val gateway: Gateway, apiKey: String)
                     (implicit override protected val exc: ExecutionContext,
                      override protected val scheduler: Scheduler, override protected val log: Logger,
                      override protected val jsonParser: JsonParser)
	extends ApiClient
{
	// ATTRIBUTES   ----------------------
	
	override protected val rootPath: String = s"https://console.vast.ai/api"
	
	override val valueResponseParser: ResponseParser[Response[Value]] = newValueResponseParser
	override val emptyResponseParser: ResponseParser[Response[Unit]] = newEmptyResponseParser
	
	// API requests too frequent: endpoint threshold=4.5*1.0
	override protected val rateLimiter: Option[RequestRateLimiter] = Some(RequestRateLimiter(1, 1.seconds))
	override protected val tooManyRequestsRetrySettings: Option[ApiClient.TooManyRequestsRetrySettings] =
		Some(TooManyRequestsRetrySettings(appliedRetryAfterRange = Span(1.seconds, 2.minutes)))
		
	
	// COMPUTED --------------------------
	
	/**
	 * @return A future that resolves into all rented Vast AI instances.
	 *         May yield full or partial failures.
	 */
	def instances = _instances("")
	
	/**
	 * Asynchronously reads all currently rented Vast AI instances
	 * @return Returns two values:
	 *         1. An iterator / buffer for reading the received instances as they arrive
	 *         1. Process completion future
	 */
	def instancesIterator: (TwoThreadBuffer.Input[VastAiInstance], Future[RequestResult[Unit]]) = {
		// Prepares the result buffers
		val buffer = new TwoThreadBuffer[VastAiInstance](100)
		val failurePointer = MayBeAssignedOnce[RequestFailure]()
		
		// Pulls instances
		pullInstances("", buffer.asOutput, failurePointer)
		
		// Returns the asynchronously populated buffer & completion future
		buffer.asInput -> failurePointer.finalStateFuture.map { _.getOrElse(Response.Success(())) }
	}
	
	private def _instances(pageToken: String): Future[TryCatch[Seq[VastAiInstance]]] =
		send(ShowInstances(pageToken)).tryFlatMapCatching { case (instances, nextPageToken) =>
			// Case: No more pages => Finishes
			if (nextPageToken.isEmpty)
				TryFuture.successCatching(instances)
			// Case: More pages => Continues recursively and merges the results
			else
				_instances(nextPageToken).mapResult {
					case TryCatch.Success(moreInstances, failures) =>
						TryCatch.Success(instances ++ moreInstances, failures)
					case TryCatch.Failure(error) => TryCatch.Success(instances, Single(error))
				}
		}
	
	
	// IMPLEMENTED  ----------------------
	
	override protected def modifyOutgoingHeaders(original: Headers): Headers = original.withBearerAuthorization(apiKey)
	override protected def makeRequestBody(bodyContent: Value): HttpEntityConvertible =
		StringBody.json(bodyContent.toJson)
		
	
	// OTHER    --------------------------
	
	// Sends the next request
	private def pullInstances(nextPageToken: String, builder: TwoThreadBuffer.Output[VastAiInstance],
	                          failurePointer: MayBeAssignedOnce[RequestFailure]): Unit =
		send(ShowInstances(nextPageToken)).forResult {
			// Case: Success => Buffers the results
			case Response.Success((instances, nextPageToken), _, _) =>
				val (_, closed, timedOut) = builder.pushIn(instances, 90.seconds)
				// Case: Last page or no need to push more data => Finishes
				if (nextPageToken.isEmpty || closed || timedOut) {
					builder.close()
					failurePointer.lock()
				}
				// Case: More pages => Continues recursively
				else
					pullInstances(nextPageToken, builder, failurePointer)
			
			// Case: Failed to read instances => Closes the buffer and populates the failure pointer
			case failure: RequestFailure =>
				builder.close()
				failurePointer.set(failure)
		}
}
