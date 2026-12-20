package utopia.nexus.controller.servlet

import utopia.flow.async.context.CloseHook
import utopia.flow.parse.file.FileExtensions._
import utopia.flow.parse.json.JsonParser
import utopia.flow.time.TimeExtensions._
import utopia.flow.util.StringExtensions._
import utopia.flow.util.logging.Logger
import utopia.nexus.controller.api.ApiRoot
import utopia.nexus.model.request.StreamOrReader

import java.nio.file.Path
import javax.servlet.ServletConfig

/**
 * An extension of [[LogicWrappingServlet]] that wraps [[ApiLogic]] and facilitates API initialization and teardown.
 * @author Mikko Hilpinen
 * @since 20.12.2026, v1.3.5
 */
abstract class ApiServlet(implicit override val jsonParser: JsonParser, override val logger: Logger)
	extends LogicWrappingServlet
{
	// ATTRIBUTES   --------------------------
	
	/**
	 * Logic used for responding to client requests.
	 * Until init has finished, or if init fails, yields 503;
	 * Otherwise contains the standard API logic.
	 */
	private var _logic: ServletLogic = ServiceUnavailableLogic.withMessage("This service hasn't fully started yet",
		logRequests = true)
	
	
	// ABSTRACT -----------------------------
	
	/**
	 * Attempts to set up access to the database.
	 * Expected to log all failures.
	 * @param webappDir Path to this service's directory
	 * @return Whether the database is now accessible
	 */
	protected def setupDbAccess(webappDir: Path): Boolean
	
	/**
	 * Sets up an [[ApiRoot]] instance.
	 *
	 * Usually this is done using `ApiRoot.newBuilder`
	 *
	 * @param contextPath Path to the API root node. E.g. if deployed as a webapp named "app", this would yield "app".
	 *                    Never ends with /.
	 *                    Pass this to ApiRoot's root path and include the root node name.
	 *                    E.g. "$contextPath/api".
	 * @return A new [[ApiRoot]] instance
	 */
	protected def setupApi(contextPath: String): ApiRoot[_, StreamOrReader]
	
	/**
	 * Finishes service initialization
	 * @param webappDir Path to this service's directory
	 */
	protected def finishInit(webappDir: Path): Unit
	
	/**
	 * This function is called before service shutdown.
	 * All processes that are not registered under [[CloseHook]] should be terminated here.
	 */
	protected def terminate(): Unit
	
	
	// IMPLEMENTED  -------------------------
	
	override def logic: ServletLogic = _logic
	
	override def init(config: ServletConfig) = {
		super.init(config)
		val context = config.getServletContext
		val webDirPath = context.getRealPath("/"): Path
		
		// Attempts to set up DB access
		// Case: DB Accessible => Sets up the API
		if (setupDbAccess(webDirPath)) {
			_logic = new ApiLogic(
				root = setupApi(context.getContextPath.notStartingWith("/").notEndingWith("/")),
				logServerErrors = true)
			
			finishInit(webDirPath)
		}
		// Case: Inaccessible => Continues to return 503, including a message describing this issue
		else
			_logic = ServiceUnavailableLogic.withMessage("Couldn't set up DB access")
	}
	
	override def destroy() = {
		// Terminates all background processes
		CloseHook.maxShutdownTime = 45.seconds
		terminate()
		CloseHook.shutdown()
		
		super.destroy()
	}
}
