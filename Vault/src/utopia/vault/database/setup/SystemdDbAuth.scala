package utopia.vault.database.setup

import utopia.flow.collection.CollectionExtensions._
import utopia.flow.parse.file.FileExtensions._
import utopia.flow.parse.string.StringFrom
import utopia.vault.database.{Connection, ConnectionPool}

import java.nio.file.Paths
import scala.util.Try

/**
 * An interface used for setting up database access for processes run under systemd / systemctl.
 * For short-lived processes, [[DbConfig]] may be a better choice.
 *
 * Reads the database password from CREDENTIALS_DIRECTORY.
 *
 * Also reads:
 *      - DB_TARGET
 *      - DB_USER
 *      - DB_DRIVER
 *      - DB_CHARSET
 *      - DB_COLLATE
 *
 * @author Mikko Hilpinen
 * @since 18.12.2026, v2.2
 */
object SystemdDbAuth
{
	// ATTRIBUTES   -----------------------------
	
	private var lastAccessResult: Option[Try[Unit]] = None
	
	
	// COMPUTED ------------------------
	
	/**
	 * Checks whether the DB is accessible using the loaded settings
	 * @param connectionPool Implicit DB connection pool used in this test
	 * @return A success or a failure
	 */
	// Uses a previously acquired result, if available
	def accessible(implicit connectionPool: ConnectionPool) = lastAccessResult.getOrElse {
		// Reads the DB access settings from the credentials store and env. variables
		val result = env("CREDENTIALS_DIRECTORY")
			.toTry { new IllegalStateException(s"Required env. variable CREDENTIALS_DIRECTORY is missing") }
			.flatMap { credDir =>
				StringFrom.path(Paths.get(credDir)/"db-password").flatMap { password =>
					val target = env("DB_TARGET", "jdbc:mysql://localhost:3306/")
					val user = env("DB_USER", "root")
					val driver = env("DB_DRIVER", "org.mariadb.jdbc.Driver")
					val charset = env("DB_CHARSET", "utf8")
					val collate = env("DB_COLLATE", "utf8_general_ci")
					
					Connection.modifySettings { _.copy(
						connectionTarget = target, user = user, password = password.trim, driver = Some(driver),
						charsetName = charset, charsetCollationName = collate
					) }
					
					connectionPool.tryWith { _.execute("SELECT 1") }
				}
			}
		lastAccessResult = Some(result)
		result
	}
	
	
	// OTHER    ------------------------
	
	private def env(varName: String, default: => String): String = env(varName).getOrElse(default)
	private def env(varName: String) = Option(System.getenv(varName)).filter { _.nonEmpty }
}
