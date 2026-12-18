package utopia.vault.database.setup

import utopia.flow.parse.json.JsonParser
import utopia.flow.util.logging.Logger
import utopia.flow.util.result.TryCatch
import utopia.flow.util.result.TryExtensions._
import utopia.vault.database.ConnectionPool

import scala.concurrent.ExecutionContext
import scala.util.Success

/**
 * An interface for setting up DB access
 * @author Mikko Hilpinen
 * @since 22.09.2026, Fuel v12.5
 */
object SetupDbAccess
{
	/**
	 * Sets up database access
	 * @param appName Name of this application (call-by-name, used if interacting with the DB config)
	 * @param trySystemd Whether to attempt Systemd-based setup first. Default = false.
	 * @param enableUserInteraction Whether to allow the user to specify connection settings, if needed.
	 *                              False if no console interaction should be done (default).
	 * @param exc Implicit execution context
	 * @param jsonParser Implicit JSON parser
	 * @param log Implicit logging interface
	 * @param connectionPool Implicit connection pool used for testing DB access
	 * @return A success or a failure
	 */
	def apply(appName: => String, trySystemd: Boolean = false, enableUserInteraction: Boolean = false)
	         (implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger, connectionPool: ConnectionPool): TryCatch[Unit] =
	{
		// May attempt to read settings via Systemd env. variables
		val systemdResult = if (trySystemd) Some(SystemdDbAuth.accessible) else None
		systemdResult match {
			// Case: Systemd setup succeeded => Success
			case Some(Success(_)) => TryCatch.Success(())
			case _ =>
				// Next, attempts to read DbConfig
				val secondaryResult = {
					if (enableUserInteraction)
						DbConfig.requestFromUser(appName)
					else
						DbConfig.read(appName)
				}
				// Case: Success
				if (secondaryResult.isSuccess)
					secondaryResult
                // Case: Failure => Returns Systemd failure, if attempted
				else
					systemdResult match {
						case Some(result) => result.toTryCatch
						case None => secondaryResult
					}
		}
	}
}
