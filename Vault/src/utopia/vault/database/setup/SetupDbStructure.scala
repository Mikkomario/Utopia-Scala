package utopia.vault.database.setup

import utopia.flow.collection.CollectionExtensions._
import utopia.flow.parse.string.Lines
import utopia.flow.util.result.TryExtensions._
import utopia.flow.parse.file.FileExtensions._
import utopia.flow.operator.equality.EqualsExtensions._
import utopia.flow.util.StringExtensions._
import utopia.vault.database.Connection
import utopia.vault.model.error.DbSetupException
import utopia.vault.sql.SqlSegment

import java.io.FileNotFoundException
import java.nio.file.Path
import scala.util.{Failure, Success, Try}

/**
 * An interface for setting up DB structure from SQL files
 * @author Mikko Hilpinen
 * @since 22.12.2026, v2.2
 */
object SetupDbStructure
{
	/**
	 * Executes all SQL statements from a directory, creating a new database if needed.
	 * Will not execute the SQL if the targeted database already exists and contains at least one table.
	 * @param dbName Name of the targeted or created database
	 * @param directory Directory from which SQL files are read. Call-by-name.
	 * @param fileSequence Names of the files to import. Call-by-name. May be partial. Case-insensitive.
	 *
	 *                     E.g. if defined as ["file1", "file2"], the first file containing "file1" will be read first,
	 *                     followed by the first file that contains "file2".
	 *
	 * @param charset Character set to apply when creating a new database. Call-by-name. Default = "utf8".
	 * @param collate Default collate to use when creating a new database. Call-by-name. Default = "utf8_general_ci".
	 * @param connection Implicit DB connection
	 * @return Returns either:
	 *         - Success(true) if DB structure was successfully set up
	 *         - Success(false) if the database already existed and was not empty
	 *         - Failure if DB structure setup failed
	 */
	def fromDirectoryIfNeeded(dbName: String, directory: => Path, fileSequence: => Iterable[String],
	                          charset: => String = "utf8", collate: => String = "utf8_general_ci")
	                         (implicit connection: Connection): Try[Boolean] =
	{
		// Checks whether the DB structure has been established
		// Sets it up if not
		if (Try { connection(SqlSegment("SHOW TABLES", databaseName = Some(dbName))).nonEmpty }.success.forall { !_ })
			fromDirectory(dbName, directory, fileSequence, charset, collate).map { _ => true }
		else
			Success(false)
	}
	/**
	 * Executes all SQL statements from a directory, creating a new database if needed.
	 * @param dbName Name of the targeted or created database
	 * @param directory Directory from which SQL files are read
	 * @param fileSequence Names of the files to import. May be partial. Case-insensitive.
	 *
	 *                     E.g. if defined as ["file1", "file2"], the first file containing "file1" will be read first,
	 *                     followed by the first file that contains "file2".
	 *
	 * @param charset Character set to apply when creating a new database. Default = "utf8".
	 * @param collate Default collate to use when creating a new database. Default = "utf8_general_ci".
	 * @param connection Implicit DB connection
	 * @return Success or failure
	 */
	def fromDirectory(dbName: String, directory: Path, fileSequence: Iterable[String],
	                  charset: String = "utf8", collate: String = "utf8_general_ci")
	                 (implicit connection: Connection) =
	{
		// Makes sure the SQL input directory exists
		// Case: Directory exists => Collects all required SQL files and makes sure they exist
		if (directory.isExistingDirectory)
			directory
				.tryIterateChildren { pathsIter =>
					val sqlPaths = pathsIter.filter { _.fileType ~== "sql" }.toOptimizedSeq
					fileSequence.tryMapAll { name =>
						sqlPaths.find { _.fileName.containsIgnoreCase(name) }.toTry {
							new FileNotFoundException(s"SQL setup file for `$name` doesn't exist")
						}
					}
				}
				.flatMap { sqlFiles =>
					// Creates and uses the database
					Try
						.apply {
							connection.execute(s"CREATE DATABASE IF NOT EXISTS $dbName DEFAULT CHARACTER SET $charset DEFAULT COLLATE $collate")
							connection.dbName = dbName
							connection.execute(s"USE $dbName")
						}
						// Applies the DB structure from the collected files
						.flatMap { _ => sqlFiles.tryUntilFails(fromFile) }
				}
		else
			Failure(new FileNotFoundException(s"SQL setup directory ${ directory.toJson } doesn't exist"))
	}
	/**
	 * Executes all SQL statements in a file
	 * @param path Path to the SQL file to read
	 * @param connection Implicit DB connection
	 * @return A success or a failure
	 */
	def fromFile(path: Path)(implicit connection: Connection) = Lines.iterate
		.path(path) { linesIter =>
			// Executes one statement at a time
			while (linesIter.hasNext) {
				val sql = linesIter.collectTo { _.contains(';') }.iterator
					// Filters out empty lines and comments
					.map { _.trim }.dropWhile { line => line.isEmpty || line.startsWith("--") }.mkString(" ")
				
				if (sql.nonEmpty)
					connection.execute(sql)
			}
		}
		.mapFailure { error => new DbSetupException(s"Failed to apply SQL: ${ path.toJson }", error) }
}
