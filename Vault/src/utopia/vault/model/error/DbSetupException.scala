package utopia.vault.model.error

/**
 * An exception that may be thrown during database setup
 * @author Mikko Hilpinen
 * @since 22.12.2026, v2.2
 */
class DbSetupException(message: String, cause: Throwable = null) extends RuntimeException(message, cause)
