package utopia.annex.model.request

import utopia.access.model.enumeration.Method
import utopia.annex.controller.ApiClient.PreparedRequest
import utopia.annex.model.request.ApiRequest.MappedApiRequest
import utopia.annex.model.response.RequestResult
import utopia.annex.util.RequestResultExtensions._
import utopia.disciple.model.request.HttpEntityConvertible
import utopia.flow.generic.model.immutable.{Model, Value}
import utopia.flow.util.result.MayHaveFailed
import utopia.flow.view.immutable.View
import utopia.flow.view.immutable.eventful.AlwaysFalse

import scala.concurrent.{ExecutionContext, Future}

object ApiRequest
{
	// TYPES    ---------------------------
	
	/**
	  * A function for finalizing the request-sending process.
	  * Accepts a prepared request and yields a future with a correctly processed / parsed request result.
	  *
	  * These functions typically apply response-parsing using the helper functions in [[PreparedRequest]].
	  */
	type Send[+A] = PreparedRequest => Future[RequestResult[A]]
	
	
	// COMPUTED ---------------------------
	
	/**
	 * @return Access to GET-request factories
	 */
	def get = GetRequest
	
	/**
	  * @return An accessor to functions for creating persisting API-requests
	  */
	def persisting = PersistingApiRequest
	
	
	// OTHER    ---------------------------
	
	/**
	  * Creates a new API request
	  * @param method Method used in this request
	  * @param path Path to the targeted server-side resource
	  * @param body Response body to apply. Default = empty.
	  * @param pathParams Parameters to send out within the request path. Default = empty.
	 * @param deprecationView A view which contains true when/if this request should be retracted
	 *                        (unless it has already been sent).
	  *                       Default = always false.
	  * @param send A function which accepts a prepared request and finalizes the sending process,
	  *             applying correct response-parsing, etc.
	  * @tparam A Type of parsed response values
	  * @return A new API request
	  */
	def apply[A](method: Method, path: String, body: Value = Value.empty, pathParams: Model = Model.empty,
	             deprecationView: View[Boolean] = AlwaysFalse)
	            (send: Send[A]): ApiRequest[A] =
		new _ApiRequest[A](method, path, pathParams, body, deprecationView)(send)
	
	/**
	  * Creates a new GET request, which doesn't parse / post-process responses.
	  * @param path Path to the targeted server-side resource
	  * @param deprecationCondition A function which yields true when/if this request should be retracted,
	  *                             if not yet sent.
	  *                             Default = always false.
	  * @return A new GET request for retrieving responses in Value format
	  */
	@deprecated("Deprecated for removal. Please use .get.value(...) instead", "v1.11")
	def getValue(path: String, deprecationCondition: => Boolean = false) =
		get.value(path, deprecationView = View(deprecationCondition))
	
	
	// NESTED   ---------------------------
	
	private class MappedApiRequest[-A, +B](wrapped: ApiRequest[A])
	                                      (f: Future[RequestResult[A]] => Future[RequestResult[B]])
		extends ApiRequest[B]
	{
		override def method: Method = wrapped.method
		override def path: String = wrapped.path
		override def pathParams: Model = wrapped.pathParams
		override def body: Either[Value, HttpEntityConvertible] = wrapped.body
		
		override def deprecated: Boolean = wrapped.deprecated
		
		override def send(prepared: PreparedRequest): Future[RequestResult[B]] = f(wrapped.send(prepared))
	}
	
	private class _ApiRequest[A](override val method: Method, override val path: String, override val pathParams: Model,
	                             bod: Value, deprecationView: View[Boolean])
	                            (f: Send[A])
		extends ApiRequest[A]
	{
		override def body: Either[Value, HttpEntityConvertible] = Left(bod)
		override def deprecated: Boolean = deprecationView.value
		
		override def send(prepared: PreparedRequest) = f(prepared)
	}
}

/**
  * Represents a request that may be sent out using an [[utopia.annex.controller.ApiClient]]
  * @tparam A type of the parsed request response body
  * @author Mikko Hilpinen
  * @since 16.6.2020, v1
  */
trait ApiRequest[+A] extends Retractable
{
	// ABSTRACT ----------------------------
	
	/**
	  * @return Request method
	  */
	def method: Method
	/**
	  * @return Request path
	 *         (not including the root path, which is defined by the request-sending interface)
	  */
	def path: String
	/**
	 * @return Parameters to send out in the request path
	 */
	// TODO: Rename to queryParams
	def pathParams: Model
	/**
	  * @return Request body or body value.
	  *         Empty value if no body should be sent.
	  */
	def body: Either[Value, HttpEntityConvertible]
	
	/**
	  * Finalizes a sending process (for this request), determining how the response body is handled
	  * @param prepared A prepared version of this request
	  * @return Future which resolves into a request result of teh correct type
	  */
	def send(prepared: PreparedRequest): Future[RequestResult[A]]
	
	
	// COMPUTED ---------------------------
	
	@deprecated("Deprecated for removal. Renamed to .deprecated.", "v1.7")
	def isDeprecated = deprecated
	
	
	// IMPLEMENTED  -----------------------
	
	override def toString = s"$method $path"
	
	
	// OTHER    ---------------------------
	
	/**
	 * @param f A mapping function applied to this request's results, if successful
	 * @param exc Implicit execution context
	 * @tparam B Type of the mapping results
	 * @return A copy of this request, which applies the specified mapping
	 */
	def map[B](f: A => B)(implicit exc: ExecutionContext) = mapResultFuture { _.mapSuccess(f) }
	/**
	 * @param f A mapping function applied to this request's results, if successful. May yield a failure.
	 * @param exc Implicit execution context
	 * @tparam B Type of the mapping results
	 * @return A copy of this request, which applies the specified mapping
	 */
	def mapOrFail[B](f: A => MayHaveFailed[B])(implicit exc: ExecutionContext) =
		mapResultFuture { _.mapOrFail(f) }
	/**
	 * @param f A mapping function that accepts a result future from this request and maps it
	 * @tparam B Type of mapped request results, when successful
	 * @return A copy of this request that applies the specified mapping function
	 */
	def mapResultFuture[B](f: Future[RequestResult[A]] => Future[RequestResult[B]]): ApiRequest[B] =
		new MappedApiRequest[A, B](this)(f)
}
