package utopia.echo.model.vastai.settings

import utopia.echo.model.vastai.settings.VastAiProcessSettings.{CopyingLogger, VastAiProcessSettingsFactory}
import utopia.flow.async.context.Scheduler
import utopia.flow.generic.model.immutable.Model
import utopia.flow.parse.file.FileExtensions._
import utopia.flow.parse.file.KeptOpenWriter
import utopia.flow.time.TimeExtensions._
import utopia.flow.time.{Duration, Today}
import utopia.flow.util.Mutate
import utopia.flow.util.StringExtensions._
import utopia.flow.util.logging.{Logger, SysErrLogger}
import utopia.flow.view.immutable.View
import utopia.flow.view.immutable.caching.Lazy

import java.nio.file.Path
import scala.concurrent.ExecutionContext

object VastAiProcessSettings
{
	// ATTRIBUTES   ----------------------
	
	private lazy val _default = apply(SysErrLogger)
	
	
	// COMPUTED --------------------------
	
	/**
	 * @param log Implicit logging interface used
	 * @return Settings applied by default
	 */
	def default(implicit log: Logger) = _default.loggingErrorsUsing(log)
	
	
	// NESTED   --------------------------
	
	/**
	 * Common trait for interfaces that allow mutation of Vast AI process settings
	 * @tparam Repr Type of the implementing class / generated instances
	 */
	trait VastAiProcessSettingsFactory[+Repr]
	{
		// ABSTRACT ----------------------
		
		/**
		 * @param intervalDuringLoading Interval between instance status updates during instance-loading
		 *                              (usually more frequent).
		 * @param intervalDuringRun Interval between instance status updates during instance-running
		 *                              (usually less frequent).
		 * @return A copy of this instance applying the specified status-check interval.
		 */
		def updatingStatusEvery(intervalDuringLoading: Duration, intervalDuringRun: Duration): Repr
		/**
		 * @param maxFailures Maximum number of consecutive instance status check failures before the
		 *                    instance gets destroyed.
		 *                    None if unlimited (usually not recommended).
		 * @return Copy of this instance applying the specified failure limit.
		 */
		def withMaxStatusCheckFailures(maxFailures: Option[Int]): Repr
		
		/**
		 * @param uncertainStateTimeout Timeout for uncertain instance states. If an instance is in an uncertain state
		 *                              for this long while loading, the loading is considered to have failed.
		 * @return A copy of this instance applying the specified timeout
		 */
		def terminatingUncertainStatesAfter(uncertainStateTimeout: Duration): Repr
		
		/**
		 * @param logger Primary logging interface to use
		 * @return A copy of these settings using the specified logging interface for error-logging
		 */
		def loggingErrorsUsing(logger: Logger): Repr
		/**
		 * Enables debug logging
		 * @param writer Interface for making debug log entries. None if debug logging should be disabled.
		 * @return Copy of this instance using the specified debug logger.
		 */
		def debugLoggingWith(writer: Option[KeptOpenWriter]): Repr
		
		
		// COMPUTED ----------------------
		
		/**
		 * @return Copy of this instance with no limit to how many times an instance status-check may fail.
		 */
		def withUnlimitedStatusCheckFailures = withMaxStatusCheckFailures(None)
		
		
		// OTHER -------------------------
		
		/**
		 * @param maxFailures Maximum number of consecutive instance status check failures before the
		 *                    instance gets destroyed.
		 * @return Copy of this instance applying the specified failure limit.
		 */
		def withMaxStatusCheckFailures(maxFailures: Int): Repr = withMaxStatusCheckFailures(Some(maxFailures))
		
		/**
		 * Enables file-based debug logging
		 * @param logDirectory Directory where debug log entries will be placed.
		 * @param exc Implicit execution context
		 * @param scheduler Implicit scheduler
		 * @param log Implicit logging implementation for logging errors (default = System.err).
		 * @return A copy of this instance debug-logging to a file in the specified directory.
		 */
		def withDebugLogDirectory(logDirectory: Path, keepOpenDuration: Duration = 30.seconds)
		                         (implicit exc: ExecutionContext, scheduler: Scheduler, log: Logger = SysErrLogger): Repr =
			debugLoggingTo((logDirectory/s"$Today-Vast-AI-log.txt").unique, keepOpenDuration)
		/**
		 * Enables file-based debug logging
		 * @param path Path to where debug logs should be placed
		 * @param keepOpenDuration Duration how long the file should be kept open after writing. Default = 30 seconds.
		 * @param exc Implicit execution context
		 * @param scheduler Implicit scheduler
		 * @param log Implicit logging interface for write failures. Default = System.err.
		 * @return Copy of this instance
		 */
		def debugLoggingTo(path: Path, keepOpenDuration: Duration = 30.seconds)
		                  (implicit exc: ExecutionContext, scheduler: Scheduler, log: Logger = SysErrLogger) =
			debugLoggingWith(KeptOpenWriter(keepOpenDuration).to(path))
		/**
		 * Enables debug logging
		 * @param writer Interface for making debug log entries.
		 * @return Copy of this instance using the specified debug logger.
		 */
		def debugLoggingWith(writer: KeptOpenWriter): Repr = debugLoggingWith(Some(writer))
	}
	
	/**
	 * Common trait for interfaces that allow Vast AI process settings -mutation by wrapping a settings instance.
	 * @tparam Repr Type of the implementing class / generated instances
	 */
	trait VastAiProcessSettingsWrapper[+Repr] extends VastAiProcessSettingsFactory[Repr]
	{
		// ABSTRACT -----------------------
		
		/**
		 * @return The wrapped / applied Vast AI process settings
		 */
		def processSettings: VastAiProcessSettings
		/**
		 * @param settings New Vast AI process settings to apply
		 * @return A copy of this instance applying the specified settings
		 */
		def withSettings(settings: VastAiProcessSettings): Repr
		
		
		// IMPLEMENTED --------------------
		
		override def updatingStatusEvery(intervalDuringLoading: Duration, intervalDuringRun: Duration): Repr =
			mapProcessSettings { _.updatingStatusEvery(intervalDuringLoading, intervalDuringRun) }
		override def withMaxStatusCheckFailures(maxFailures: Option[Int]): Repr =
			mapProcessSettings { _.withMaxStatusCheckFailures(maxFailures) }
		override def terminatingUncertainStatesAfter(uncertainStateTimeout: Duration): Repr =
			mapProcessSettings { _.terminatingUncertainStatesAfter(uncertainStateTimeout) }
		override def loggingErrorsUsing(logger: Logger): Repr =
			mapProcessSettings { _.loggingErrorsUsing(logger) }
		override def debugLoggingWith(writer: Option[KeptOpenWriter]): Repr =
			mapProcessSettings { _.debugLoggingWith(writer) }
		
		
		// OTHER    -----------------------
		
		/**
		 * @param f A mapping function to apply to the wrapped Vast AI process settings
		 * @return Copy of this instance with mapped settings
		 */
		def mapProcessSettings(f: Mutate[VastAiProcessSettings]) = withSettings(f(processSettings))
	}
	
	/**
	 * A logger that wraps another instance and copies log entries to the debug log, also.
	 * @param delegate The primary wrapped logger instance
	 * @param debugLog Debug logging interface
	 */
	private class CopyingLogger(delegate: Logger, debugLog: KeptOpenWriter) extends Logger
	{
		override def apply(error: Option[Throwable], message: String, details: Model): Unit = {
			// Performs the primary logging
			delegate(error, message, details)
			// Copies to the debug log
			debugLog { writer =>
				error match {
					case Some(error) =>
						writer.println(s"${ message.appendIfNotEmpty(": ") }${ error.getClass.getSimpleName }: ${
							error.getLocalizedMessage }")
					case None =>
						if (message.nonEmpty)
							writer.println(message)
				}
				if (details.hasNonEmptyValues) {
					writer.println("Details:")
					details.nonEmptyPropertiesIterator.foreach { prop =>
						writer.println(s"- ${ prop.name }: ${ prop.value.toString }")
					}
				}
			}
		}
	}
}

/**
 * Settings for controlling how a Vast AI process functions
 * @param mainLogger Primary logging interface used for recording errors and warnings
 * @param statusCheckIntervalDuringLoading Interval between instance status updates during instance-loading
 * @param statusCheckIntervalDuringRunning Interval between instance status updates
 *                                         while the instance is running / active
 * @param maxStatusCheckFailures Maximum number of consecutive instance status check failures before the
 *                               instance gets terminated / destroyed. None if unlimited.
 * @param uncertainStatusTimeout Timeout for uncertain instance states. If an instance is in an uncertain state
 *                               for this long while loading, the loading is considered to have failed.
 * @param debugLogger Debug-logging interface used. None if no debug-logging is performed.
 * @author Mikko Hilpinen
 * @since 04.12.2026, v1.6
 */
case class VastAiProcessSettings(private val mainLogger: Logger,
                                 statusCheckIntervalDuringLoading: Duration = 10.seconds,
                                 statusCheckIntervalDuringRunning: Duration = 30.seconds,
                                 maxStatusCheckFailures: Option[Int] = Some(5),
                                 uncertainStatusTimeout: Duration = 1.minutes,
                                 debugLogger: Option[KeptOpenWriter] = None)
	extends VastAiProcessSettingsFactory[VastAiProcessSettings]
{
	// ATTRIBUTES   ---------------------------
	
	private val loggerView = debugLogger match {
		case Some(debugLog) => Lazy { new CopyingLogger(mainLogger, debugLog) }
		case None => View.fixed(mainLogger)
	}
	
	
	// COMPUTED -------------------------------
	
	/**
	 * @return The logging interface to use. Copies all entries to the debug log, if applicable.
	 */
	implicit def log: Logger = loggerView.value
	
	
	// IMPLEMENTED  ---------------------------
	
	override def updatingStatusEvery(intervalDuringLoading: Duration,
	                                 intervalDuringRun: Duration): VastAiProcessSettings =
		copy(statusCheckIntervalDuringLoading = intervalDuringLoading,
			statusCheckIntervalDuringRunning = intervalDuringRun)
	override def withMaxStatusCheckFailures(maxFailures: Option[Int]): VastAiProcessSettings =
		copy(maxStatusCheckFailures = maxFailures)
	override def terminatingUncertainStatesAfter(uncertainStateTimeout: Duration): VastAiProcessSettings =
		copy(uncertainStatusTimeout = uncertainStateTimeout)
	override def loggingErrorsUsing(logger: Logger): VastAiProcessSettings = copy(mainLogger = logger)
	override def debugLoggingWith(writer: Option[KeptOpenWriter]): VastAiProcessSettings = copy(debugLogger = writer)
}
