package utopia.echo.model.response

import utopia.annex.model.manifest.SchrodingerState
import utopia.annex.model.manifest.SchrodingerState.Alive
import utopia.bunnymunch.jawn.JsonBunny
import utopia.echo.model.ChatMessage
import utopia.echo.model.error.ParseException
import utopia.echo.model.response.BufferedReplyLike.{escapedEscapeRegex, invalidArrayRegex, lineCommentRegex}
import utopia.flow.async.TryFuture
import utopia.flow.collection.CollectionExtensions._
import utopia.flow.parse.string.Regex
import utopia.flow.util.StringExtensions._
import utopia.flow.util.result.TryExtensions._
import utopia.flow.view.immutable.eventful.{AlwaysFalse, Fixed}
import utopia.flow.view.template.eventful.{Changing, Flag}

import java.time.Instant
import scala.concurrent.Future
import scala.util.Try

object BufferedReplyLike
{
	// ATTRIBUTES   ------------------------
	
	private val invalidArrayRegex =
		Regex.escape(',') + Regex.whitespaceOrNewline.anyTimes.withinParentheses + Regex.escape(']')
	// FIXME: I don't think the response is supposed to contain newlines, so this seems redundant
	private val lineCommentRegex =
		Regex.escape('/').times(2) + (!Regex.newLine.anyTimes).withinParentheses + Regex.newLine
	private val escapedEscapeRegex = Regex.escape('\\').times(2)
}

/**
 * Common trait for Ollama responses which have been fully received & buffered
 * @tparam Repr Implementing type of this trait
 * @author Mikko Hilpinen
 * @since 12.01.2025, v1.2
 */
trait BufferedReplyLike[+Repr] extends ReplyLike[Repr]
{
	// ABSTRACT ------------------------
	
	/**
	 * @return This response
	 */
	def self: Repr
	
	/**
	 * @return Statistics about token usage in this interaction
	 */
	def tokenUsage: TokenUsage
	
	/**
	 * @return The wrapped reply message
	 */
	def message: ChatMessage
	
	
	// COMPUTED ------------------------
	
	/**
	 * Finds and parses JSON contents from a completed response.
	 * Assumes that the reply is requested as a single JSON array.
	 * Supports situations where the response contains other text, also.
	 * @return A JSON array parsed from the contents of this response.
	 */
	def jsonArray = closedJsonEntity('[', ']', "JSON array").flatMap { _.tryVector }
	/**
	 * Finds and parses JSON contents from a completed response.
	 * Assumes that the reply is requested as a single JSON object.
	 * Supports situations where the response contains other text, also.
	 * @return A JSON object parsed from the contents of this response.
	 */
	def jsonObject = closedJsonEntity('{', '}', "JSON object").flatMap { _.tryModel }
	
	
	// IMPLEMENTED  --------------------
	
	override def isBuffered: Boolean = true
	
	override def future: Future[Try[Repr]] = TryFuture.success(self)
	
	override def state: SchrodingerState = Alive
	
	override def textPointer: Changing[String] = Fixed(text)
	override def thoughtsPointer: Changing[String] = Fixed(thoughts)
	override def newTextPointer: Changing[String] = Fixed(text)
	override def thinkingFlag: Flag = AlwaysFalse
	override def lastUpdatedPointer: Changing[Instant] = Fixed(lastUpdated)
	
	
	// OTHER    ------------------------
	
	private def closedJsonEntity(startChar: Char, endChar: Char, searchedEntityName: => String) = {
		val text = this.text
		Some(text.indexOf(startChar)).filter { _ >= 0 }
			.toTry { new NoSuchElementException(s"No $searchedEntityName is present in '$text'") }
			.flatMap { start =>
				Some(text.lastIndexOf(endChar)).filter { _ > start }
					.toTry { new NoSuchElementException(s"No complete $searchedEntityName is present in '$text'") }
					.flatMap { end =>
						// It's possible that the LLM escaped an escape sign. We'll convert these back to normal.
						val parsedPart = text.substring(start, end + 1).replaceEachMatchOf(escapedEscapeRegex, "\\")
						val defaultResult = JsonBunny.munch(parsedPart)
						// Sometimes the parsing fails because of ",]" text entries.
						// Attempts to remove these, just in case.
						// Removes comments and control characters as well
						defaultResult.orElse {
							val fixedStr = parsedPart
								.replaceEachMatchOf(invalidArrayRegex, "]").replaceEachMatchOf(lineCommentRegex, "\\n")
								.stripControlCharacters
							if (fixedStr.length == parsedPart.length)
								defaultResult.mapFailure { new ParseException(s"Failed to parse '$text'", _) }
							else
								JsonBunny.munch(fixedStr)
									.mapFailure { new ParseException(s"Failed to parse '$fixedStr'", _) }
						}
					}
			}
	}
}
