package utopia.vault.database.setup

import utopia.flow.collection.immutable.Single
import utopia.flow.generic.casting.ValueConversions._
import utopia.flow.generic.model.immutable.Value
import utopia.flow.parse.json.JsonParser
import utopia.flow.util.StringExtensions._
import utopia.flow.util.console.ConsoleExtensions._
import utopia.flow.util.logging.Logger
import utopia.flow.util.result.TryCatch
import utopia.flow.util.result.TryExtensions._
import utopia.flow.util.{AppConfig, Mutate}
import utopia.vault.database.{Connection, ConnectionPool, ConnectionSettings}

import scala.concurrent.ExecutionContext
import scala.io.StdIn
import scala.util.{Failure, Success, Try}

/**
 * Used for setting up database access and for storing access settings between sessions.
 * @author Mikko Hilpinen
 * @since 18.12.2026, v2.2
 */
object DbConfig
{
	// ATTRIBUTES   ---------------------------
	
	private val defaultTarget = "jdbc:mysql://localhost:3306/"
	private val defaultDriver = "org.mariadb.jdbc.Driver"
	private val defaultCharset = "utf8"
	private val defaultCollate = "utf8_general_ci"
	
	/**
	 * The created AppConfig instance is stored here
	 */
	private var config: Option[AppConfig] = None
	/**
	 * Stores the latest [[testAccess]] result.
	 */
	private var lastAccessResult: Option[Try[Unit]] = None
	
	
	// OTHER    -----------------------------
	
	/**
	 * Attempts to set up DB access by reading previously specified DB config
	 * @param appName Name of this application. Determines the DB-settings-file location.
	 * @param exc Implicit execution context
	 * @param jsonParser Implicit JSON parser
	 * @param log Implicit logging interface
	 * @param connectionPool Implicit connection pool for testing DB access
	 * @return A success or a failure.
	 *         Yields a partial failure if there were recoverable errors related to the DB config file-location.
	 */
	def read(appName: => String)(implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger,
	                             connectionPool: ConnectionPool) =
	{
		// Checks whether DB access status has already been tested
		lastAccessResult match {
			// Case: Already tested => Yields the previous result
			case Some(accessResult) => accessResult.toTryCatch
				// Case: Not tested yet => Proceeds to set up DB access
			case None =>
				_setup(appName).flatMap {
					// Case: Config has been properly set up => Makes sure the DB is really accessible
					case Right(_) => testAccess().toTryCatch
					// Case: Config doesn't contain the required information => Fails
					case Left((_, error)) => TryCatch.Failure(error)
				}
		}
	}
	
	/**
	 * Requests database access settings from the user, if necessary.
	 * @param appName Name of this application
	 * @param confirmNoPassword Whether to request a confirmation if the user provides no password. Default = false.
	 * @return Success or failure. May include partial (non-critical) failures.
	 */
	def requestFromUser(appName: String, confirmNoPassword: Boolean = false)
	                   (implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger,
	                    connectionPool: ConnectionPool) =
	{
		val setupResult = _setup(appName)
		// Tests whether immediately accessible
		val specified = setupResult.success.exists { _.isRight }
		val initialTestResult = if (specified) Some(testAccess()) else None
		
		initialTestResult match {
			// Case: Immediately accessible => Resolves
			case Some(Success(_)) => TryCatch.Success((), setupResult.failures)
			// Case: Not yet accessible => Asks whether to set up access
			case _ =>
				if (StdIn.ask(
					if (specified)
						"The database is not accessible with the current user & password. \nSpecify the correct values now?"
					else
						"Database access settings have not been specified yet. \nSpecify them now?",
					default = true))
				{
					val user = StdIn.readNonEmptyLine("DB user (default = root):").getOrElse("root")
					val password = StdIn.printAndReadLine("DB password:")
					if (password.isEmpty && confirmNoPassword &&
						!StdIn.ask("You specified no password. \nAccess the database without a password?"))
						TryCatch.Failure(new IllegalStateException("The user didn't want to specify a password"))
					else {
						val additionalFailures = specify(appName, user, password)
						testAccess().toTryCatch.withAdditionalFailures(setupResult.failures ++ additionalFailures)
					}
				}
				// Case: User didn't want to specify the access settings
				else
					TryCatch.Failure(new IllegalStateException("The user didn't want to specify DB access settings"))
		}
	}
	
	/**
	 * Changes the DB access user & password. Remembers them for future sessions, if possible.
	 * @param appName Name of this application. Determines where DB access credentials are stored.
	 * @param user User used for accessing the DB
	 * @param password Password used for authenticating this user
	 * @param target Connection target to apply. Empty if the earlier value or default should be applied instead
	 *               (default).
	 * @param driver Driver to use. Empty if the earlier value or default should be applied instead (default).
	 * @param charset Default charset to use. Empty if the earlier value or default should be applied instead (default).
	 * @param collate Default charset collation to use.
	 *                Empty if the earlier value or default should be applied instead (default).
	 * @return Encountered non-critical failures
	 */
	def specify(appName: String, user: String, password: String, target: String = "", driver: String = "",
	            charset: String = "", collate: String = "")
	           (implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger) =
		setupConfig(appName) match {
			case TryCatch.Success(config: AppConfig, setupFailures) =>
				_specify(config, user, password, target, driver, charset, collate)
				setupFailures
			
			case TryCatch.Failure(error) =>
				Connection.modifySettings { _.copy(
					connectionTarget = target.nonEmptyOrElse(defaultTarget),
					user = user, password = password,
					driver = Some(defaultDriver),
					charsetName = defaultCharset, charsetCollationName = defaultCollate
				) }
				println("Notice: Because app configuration files couldn't be created, these settings can't be stored.")
				Single(error)
		}
	// Target, etc. are optional
	private def _specify(config: AppConfig, user: String, password: String, target: String, driver: String,
	                     charset: String, collate: String) =
	{
		// Remembers the new settings
		config("user") = user
		config("password") = password
		if (target.nonEmpty)
			config("target") = target
		if (driver.nonEmpty)
			config("driver") = driver
		if (charset.nonEmpty)
			config("charset") = s"$charset;$collate"
		
		// Updates DB access settings
		updateDbAccess(config, user, password)
	}
	
	/**
	 * Updates the DB connection target.
	 * Persists this setting between sessions.
	 * @param appName Name of this application (call-by-name)
	 * @param connectionTarget Connection target to apply
	 * @param exc Implicit execution context
	 * @param jsonParser Implicit JSON parser
	 * @param log Implicit logging interface
	 * @return Success or failure. May yield partial failures if app config is not fully available.
	 */
	def specifyTarget(appName: => String, connectionTarget: String)
	                 (implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger) =
		updateSetting(appName, "target", connectionTarget) { _.copy(connectionTarget = connectionTarget) }
	/**
	 * Updates the DB driver class.
	 * Persists this setting between sessions.
	 * @param appName Name of this application (call-by-name)
	 * @param driver Name of the driver class to use
	 * @param exc Implicit execution context
	 * @param jsonParser Implicit JSON parser
	 * @param log Implicit logging interface
	 * @return Success or failure. May yield partial failures if app config is not fully available.
	 */
	def specifyDriver(appName: => String, driver: String)
	                 (implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger) =
		updateSetting(appName, "driver", driver) { _.copy(driver = driver.ifNotEmpty) }
	/**
	 * Updates the default charset settings.
	 * Persists this setting between sessions.
	 * @param appName Name of this application (call-by-name)
	 * @param charset Name of the default charset
	 * @param collate Character set collation to apply
	 * @param exc Implicit execution context
	 * @param jsonParser Implicit JSON parser
	 * @param log Implicit logging interface
	 * @return Success or failure. May yield partial failures if app config is not fully available.
	 */
	def specifyCharset(appName: => String, charset: String, collate: String)
	                  (implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger) =
		updateSetting(appName, "charset", s"$charset;$collate") {
			_.copy(charsetName = charset, charsetCollationName = collate)
		}
	
	private def updateSetting(appName: => String, key: String, value: Value)
	                         (updateConnection: Mutate[ConnectionSettings])
	                         (implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger) =
		setupConfig(appName).map { config =>
			config(key) = value
			Connection.modifySettings(updateConnection)
		}
	
	private def _setup(appName: => String)(implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger) =
		setupConfig(appName).map { config =>
			config.tryGet("password") { _.tryString }
				.map { password => updateDbAccess(config, config("user").stringOr("root"), password) } match
			{
				case Success(_) => Right(())
				case Failure(error) => Left(config -> error)
			}
		}
	
	private def testAccess()(implicit connectionPool: ConnectionPool) = {
		val result = connectionPool.tryWith { _.execute("SELECT 1") }
		lastAccessResult = Some(result)
		result
	}
	
	private def setupConfig(appName: => String)(implicit exc: ExecutionContext, jsonParser: JsonParser, log: Logger) =
		config match {
			case Some(config) => TryCatch.Success(config)
			case None =>
				// Loads or creates the configuration file
				val result = AppConfig(appName, "db-access-config.json", allowWorkingDirectoryAsAppDirectory = true)
				config = result.success
				result
		}
	
	private def updateDbAccess(config: AppConfig, user: String, password: String) = {
		val (charset, collate) = config("charset").string match {
			case Some(custom) => custom.splitAtFirst(";").map { _.trim }.toTuple
			case None => defaultCharset -> defaultCollate
		}
		Connection.modifySettings { _.copy(
			connectionTarget = config("target").stringOr(defaultTarget),
			user = user, password = password,
			driver = Some(config("driver").stringOr(defaultDriver)),
			charsetName = charset, charsetCollationName = collate
		) }
	}
}
