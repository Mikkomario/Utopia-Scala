package utopia.echo.controller.vastai.vllm

import utopia.annex.controller.LockingRequestQueue
import utopia.echo.controller.client.{LlmServiceClient, VastAiApiClient}
import utopia.echo.controller.vastai.{SelectOffer, SshExecutor, VastAiServiceProcess}
import utopia.echo.model.enumeration.ServiceState
import utopia.echo.model.request.openai.ListOpenAiModels
import utopia.echo.model.response.openai.OpenAiModelInfo
import utopia.echo.model.tokenization.TokenCount
import utopia.echo.model.unit.ByteCount
import utopia.echo.model.vastai.instance.offer.Offer
import utopia.echo.model.vastai.instance.{BasicInstanceInfo, NewInstanceFoundation, VastAiInstance}
import utopia.echo.model.vastai.settings.VastAiVllmSettings
import utopia.echo.model.vastai.settings.VastAiVllmSettings.VastAiVllmSettingsWrapper
import utopia.flow.async.context.Scheduler
import utopia.flow.async.process.Loop
import utopia.flow.collection.CollectionExtensions._
import utopia.flow.collection.immutable.Pair
import utopia.flow.time.Now
import utopia.flow.time.TimeExtensions._
import utopia.flow.util.StringExtensions._
import utopia.flow.util.logging.Logger
import utopia.flow.view.immutable.View
import utopia.flow.view.immutable.eventful.Fixed
import utopia.flow.view.mutable.Settable
import utopia.flow.view.mutable.async.Volatile
import utopia.flow.view.template.eventful.{Changing, Flag}

import scala.concurrent.{ExecutionContext, Future}
import scala.language.implicitConversions

object VastAiVllmProcess
{
	// IMPLICIT -----------------------
	
	// Implicitly treats this object as a factory
	implicit def objectAsFactory(o: VastAiVllmProcess.type)(implicit log: Logger): VastAiVllmProcessFactory =
		o.withSettings(VastAiVllmSettings.default)
		
	
	// OTHER    ---------------------------
	
	/**
	 * @param settings Settings to apply
	 * @return A new factory for constructing Vast AI + vLLM processes
	 */
	def withSettings(settings: VastAiVllmSettings) = VastAiVllmProcessFactory(settings)
			
	
	// NESTED   ---------------------------
	
	case class VastAiVllmProcessFactory(vllmSettings: VastAiVllmSettings)
		extends VastAiVllmSettingsWrapper[VastAiVllmProcessFactory]
	{
		// IMPLEMENTED  ----------------------
		
		override def withSettings(settings: VastAiVllmSettings): VastAiVllmProcessFactory =
			copy(vllmSettings = settings)
			
		
		// OTHER    -------------------------
		
		/**
		 *
		 * @param selectOffer Logic for selecting a Vast AI instance offer
		 * @param modelSize Size of the used model. Used for calculating the reserved disk space.
		 *                  If various model sizes are used, specify the largest.
		 * @param chooseSetup A function for choosing the image or Vast AI template to use
		 *                    and for determining the starting state.
		 *
		 *                    Receives two values:
		 *                    1. The accepted offer or the reused instance
		 *                    1. Whether an instance was reused (boolean)
		 *
		 *                    Yields four values:
		 *                    1. Instance-creation settings. These are ignored when reusing instances.
		 *                    1. Expected initial vLLM service state at the remote instance
		 *                    1. Maximum context size applied or applicable
		 *                    1. Name of the model to start vLLM with.
		 *                       Optional if vLLM is started automatically by the image / template.
		 * @param exc Implicit execution context to use
		 * @param scheduler Implicit scheduler used
		 * @param vastAiClient Implicit Vast AI client interface to use
		 * @return A new Vast AI + vLLM process (not started)
		 */
		def apply(selectOffer: SelectOffer, modelSize: ByteCount)
		         (chooseSetup: (BasicInstanceInfo, Boolean) => (NewInstanceFoundation, ServiceState, TokenCount, String))
		         (implicit exc: ExecutionContext, scheduler: Scheduler, vastAiClient: VastAiApiClient) =
			new VastAiVllmProcess(selectOffer, modelSize, vllmSettings)(chooseSetup)
	}
}

/**
 * A process for setting up and managing a vLLM server on a rented Vast AI instance
 * @param selectOffer Logic for selecting a Vast AI instance offer
 * @param modelSize Size of the used model. Used for calculating the reserved disk space.
 *                  If various model sizes are used, specify the largest.
 * @param settings Settings to apply
 * @param chooseSetup A function for choosing the image or Vast AI template to use
 *                    and for determining the starting state.
 *
 *                    Receives two values:
 *                    1. The accepted offer or the reused instance
 *                    1. Whether an instance was reused (boolean)
 *
 *                    Yields four values:
 *                    1. Instance-creation settings. These are ignored when reusing instances.
 *                    1. Expected initial vLLM service state at the remote instance
 *                    1. Maximum context size applied or applicable
 *                    1. Name of the model to start vLLM with.
 *                       Optional if vLLM is started automatically by the image / template.
 *
 * @author Mikko Hilpinen
 * @since 26.02.2026, v1.5
 */
class VastAiVllmProcess(selectOffer: SelectOffer, modelSize: ByteCount, settings: VastAiVllmSettings)
                       (chooseSetup: (BasicInstanceInfo, Boolean) => (NewInstanceFoundation, ServiceState, TokenCount, String))
                       (implicit exc: ExecutionContext, scheduler: Scheduler, vastAiClient: VastAiApiClient)
	extends VastAiServiceProcess[LlmServiceClient, (LockingRequestQueue, OpenAiModelInfo, TokenCount), OpenAiModelInfo](
		selectOffer, modelSize + settings.additionalReservedDisk, settings.serviceSettings)
{
	import settings.serviceSettings.processSettings.log
	
	// ATTRIBUTES   ------------------------
	
	/**
	 * Name of the model to serve. Specified when creating or reusing an instance.
	 */
	private var modelToServe: String = ""
	/**
	 * Applied maximum context size. Specified when creating or reusing an instance.
	 */
	private var _maxContextSize: TokenCount = TokenCount.zero
	
	
	// COMPUTED --------------------------
	
	/**
	 * @return Maximum context size applied on the model.
	 *         None if maximum context size hasn't been determined (i.e. if no offer has been accepted yet).
	 */
	def maxContextSize = _maxContextSize.ifPositive
	
	
	// IMPLEMENTED  ----------------------
	
	override protected def chooseImage(acceptedOffer: Offer): (NewInstanceFoundation, ServiceState) = {
		val (base, vllmDefaultState, contextSize, model) = chooseSetup(acceptedOffer, false)
		modelToServe = model
		_maxContextSize = contextSize
		
		base -> vllmDefaultState
	}
	override protected def onInstanceReuse(instance: VastAiInstance): ServiceState = {
		val (_, vllmDefaultState, contextSize, model) = chooseSetup(instance, true)
		modelToServe = model
		_maxContextSize = contextSize
		vllmDefaultState
	}
	
	override protected def initializeService(ssh: SshExecutor): (LlmServiceClient, String) = {
		val (localPort, remotePort) = forwardedPorts.getOrElse(Pair.twice(8000)).toTuple
		val internalClient = new LlmServiceClient(settings.gateway, s"http://127.0.0.1:$localPort/v1",
			maxParallelRequests = settings.maxParallelRequests)
		
		val startupCommand = {
			if (serviceAutoRuns)
				""
			else {
				// Uses either python or vllm, depending on how vLLM was installed
				val baseCommand = {
					if (shouldInstall)
						s"source ~/miniconda/etc/profile.d/conda.sh && conda activate vllm-env && exec python -m vllm.entrypoints.openai.api_server${
							modelToServe.mapIfNotEmpty { model => s" --model '$model'" } }"
					// TODO: This CUDA_VISIBLE_DEVICES is experimental. Maybe remove
					else
						s"CUDA_VISIBLE_DEVICES=0 exec vllm serve $modelToServe"
				}
				// TODO: Add --tensor-parallel-size N
				s"$baseCommand --max-model-len ${
					_maxContextSize.value } --host 127.0.0.1 --port $remotePort --gpu-memory-utilization ${
					settings.maxGpuUtil }${ settings.extraStartupArgs.prependIfNotEmpty(" ") }"
			}
		}
		
		internalClient -> startupCommand
	}
	
	override protected def attemptServiceConnection(service: LlmServiceClient,
	                                                deprecationView: View[Boolean]): Future[Either[Boolean, OpenAiModelInfo]] =
	{
		// Also fails the request if it takes too long
		val requestDeprecates = Now + 90.seconds
		service.push(ListOpenAiModels.withDeprecationView(View { deprecationView.value || Now >= requestDeprecates }))
			.map { result =>
				result.success.flatMap { _.headOption } match {
					// Case: Models are available => Finishes successfully
					case Some(model) => Right(model)
					
					// Case: No models are available yet => Signals to continue attempts
					case None =>
						if (result.isSuccess)
							debugLog("No models are available yet")
						else
							result.failure.foreach { log(_, "GET /models failed") }
							
						Left(true)
				}
			}
	}
	
	override protected def initializeClient(service: LlmServiceClient, setupResult: OpenAiModelInfo,
	                                        stopFlag: Flag): (LockingRequestQueue, OpenAiModelInfo, TokenCount) =
		(LockingRequestQueue.wrap(service, stopFlag), setupResult, _maxContextSize)
	
	override protected def monitorRequestTimeouts(client: (LockingRequestQueue, OpenAiModelInfo,
		TokenCount), service: LlmServiceClient, timedOutFlag: Settable, continueView: View[Boolean]): Unit =
	{
		if (settings.noResponseTimeout.isFinite) {
			val queue = client._1
			// Compares timeout against the earliest request queue time, or the earliest recorded request start time
			// This is in order to avoid timeouts for requests that have been queued (but not running) for a long time
			debugLog("Starts monitoring request timeouts")
			val lastRecordedStartTimeP = Volatile(Now.toInstant)
			Loop.after(settings.noResponseTimeout) {
				// Case: Already requested to stop => Exits this loop
				if (shouldHurry)
					None
				else
					queue.pendingRequests.notEmpty match {
						// Case: One or more requests are being executed => Checks if any of them are too old
						case Some(requests) =>
							val timeoutThreshold = Now - settings.noResponseTimeout
							lazy val earliestRequestTime = requests.iterator.map { _.queueTime }.min max
								lastRecordedStartTimeP.value
							// Case: At least one request has timed out (and no requests have been completed recently)
							//       => Remembers the instance state & requests the API to stop
							if (queue.lastRequestCompletionTime <= timeoutThreshold &&
								earliestRequestTime <= timeoutThreshold)
							{
								debugLog(s"Requests started timing out (${ (Now - earliestRequestTime).description })")
								timedOutFlag.set()
								None
							}
							// Case: No request has timed out => Updates the start time
							else {
								debugLog("No request timed out")
								requests
									.findMap { request => Some(request.result.startFuture).filterNot { _.isCompleted } }
									.foreach { _.onComplete { _ => lastRecordedStartTimeP.value = Now } }
								
								// Schedules the next check
								Some((earliestRequestTime max queue.lastRequestCompletionTime) +
									settings.noResponseTimeout)
							}
						
						// Case: No pending requests => No timeout is possible
						case None =>
							debugLog("No requests are pending")
							Some(settings.noResponseTimeout)
					}
			}
		}
	}
	
	override protected def stopService(service: LlmServiceClient,
	                                   client: Option[(LockingRequestQueue, OpenAiModelInfo, TokenCount)]): (Future[Any], Changing[Int]) =
		client match {
			// Case: Client initialized => Assumes that it has already been requested to stop
			case Some((client, _, _)) => client.stopFuture -> client.pendingRequestCountPointer
			// Case: No client initialized => No stop is needed
			case None => Future.unit -> Fixed(0)
		}
}
