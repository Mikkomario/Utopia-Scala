package utopia.flow.time

import java.time.format.DateTimeFormatter

/**
 * Stores commonly used date formats as static values
 * @author Mikko Hilpinen
 * @since 07.12.2026, v2.9
 */
object CommonDateFormats
{
	/**
	 * A date time formatter which includes (local) time in hours, minutes and seconds (HH:mm:ss)
	 */
	val timeSeconds = DateTimeFormatter.ofPattern("HH:mm:ss")
}
