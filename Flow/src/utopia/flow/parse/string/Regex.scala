package utopia.flow.parse.string

import utopia.flow.collection.CollectionExtensions._
import utopia.flow.collection.immutable.{OptimizedIndexedSeq, Pair, Single}
import utopia.flow.error.RegexError
import utopia.flow.operator.{Identity, MaybeEmpty}
import utopia.flow.parse.string.Regex.{MatchesIteratorFactory, unbracketableChars}
import utopia.flow.util.EitherExtensions._
import utopia.flow.util.Mutate
import utopia.flow.util.RangeExtensions._
import utopia.flow.view.immutable.View
import utopia.flow.view.immutable.caching.Lazy
import utopia.flow.view.mutable.caching.ResettableLazy

import java.util.regex.{Matcher, Pattern}
import scala.collection.immutable.VectorBuilder
import scala.language.implicitConversions

object Regex
{
	// ATTRIBUTES   ---------------------
	
	/**
	 * A regular expression that matches any single character
	 */
	val anySingle = Regex(".")
	/**
	 * A regular expression that matches any string of characters
	 */
	val any = anySingle.anyTimes
	
	/**
	 * A regular expression that matches the start of a line / input
	 */
	lazy val startOfLine = Regex("^")
	/**
	 * A regular expression that matches the start of the input string
	 */
	lazy val startOfString = Regex("\\A")
	/**
	 * A regular expression that matches the end of input string
	 */
	lazy val endOfString = Regex("\\Z")
	
	/**
	  * Accepts individual digits [0-9]
	  */
	val digit = Regex("\\d")
	/**
	 * Accepts all characters, except digits
	 */
	lazy val nonDigit = Regex("\\D")
	/**
	 * Accepts only horizontal whitespace characters
	 */
	val whitespace = Regex("\\h")
	/**
	 * Accepts only whitespace characters, including newline
	 */
	val whitespaceOrNewline = Regex("\\s")
	/**
	 * Accepts all characters, except whitespace characters
	 */
	val nonWhiteSpace = Regex("\\S")
	/**
	  * Accepts alphanumeric (ASCII) characters and underscores
	  */
	lazy val wordCharacter = Regex("\\w")
	/**
	  * Contains alphanumeric (ASCII) words with underscores
	  */
	lazy val word = wordCharacter.oneOrMoreTimes
	/**
	  * @see [[https://www.regular-expressions.info/wordboundaries.html]]
	  */
	lazy val wordBoundary = Regex("\\b")
	/**
	 * Accepts newline characters
	 */
	val newLine = Regex("\\R")
	
	lazy val lowerCaseLetter = Regex("[a-zåäö]")
	lazy val upperCaseLetter = Regex("[A-ZÅÄÖ]")
	/**
	 * Accepts lower- and upper-case letters
	 */
	lazy val letter = Regex("[a-zA-ZåäöÅÄÖ]")
	
	/**
	 * Accepts any positive integer
	 */
	lazy val positiveInteger = digit.oneOrMoreTimes
	/**
	 * Accepts any integer (positive or negative)
	 */
	lazy val integer = Regex("\\-").noneOrOnce + positiveInteger
	/**
	 * Accepts digits and characters
	 */
	lazy val letterOrDigit = Regex("[a-zA-ZåäöÅÄÖ\\d]")
	/**
	 * Accepts positive integers and decimal numbers
	 */
	lazy val positiveNumber = digit.oneOrMoreTimes + (Regex("[.,]") + digit.oneOrMoreTimes).withinParentheses.noneOrOnce
	/**
	 * Accepts any integer or decimal number
	 */
	lazy val number = Regex("\\-").noneOrOnce + positiveNumber
	
	/**
	 * Accepts any character that appears in a (decimal) number
	 */
	lazy val numberPart = Regex("[-\\d,\\.]")
	/**
	 * Accepts any character that accepts in a positive (decimal) number
	 */
	lazy val positiveNumberPart = Regex("[\\d,\\.]")
	/**
	 * Accepts any character that appears in an integer (positive or negative)
	 */
	lazy val integerPart = Regex("[-\\d]")
	
	/**
	 * A regular expression that matches the forward slash character "/"
	 */
	lazy val forwardSlash = escape('/')
	/**
	 * A regular expression that matches a single (non-escaped) backslash
	 */
	lazy val backslash = apply("\\\\")
	/**
	 * A regular expression that matches a single forward slash, or a non-escaped backslash
	 */
	lazy val slash = (forwardSlash || backslash).withinParentheses
	
	/**
	 * A regular expression that finds parenthesis ( ) content
	 */
	lazy val parentheses = escape('(').followedBy(any).followedBy(escape(')'))
	
	lazy val comma = escape(',')
	lazy val dot = escape('.')
	lazy val semicolon = escape(';')
	lazy val dash = escape('-')
	
	private val unbracketableChars = Set[Char]('[', ']', '(', ')', '|')
	
	
	// COMPUTED --------------------------
	
	@deprecated("Renamed to .whitespace", "v2.8.1")
	def whiteSpace = whitespace
	
	/**
	 * Accepts lower- and upper-case letters
	 */
	@deprecated("Renamed to .letter", "v2.2")
	def alpha = letter
	/**
	 * Accepts any positive integer
	 */
	@deprecated("Renamed to .positiveInteger", "v2.2")
	def numericPositive = positiveInteger
	/**
	 * Accepts any integer (positive or negative)
	 */
	@deprecated("Renamed to .integer", "v2.2")
	def numeric = integer
	/**
	 * Accepts digits and characters
	 */
	@deprecated("Renamed to .letterOrDigit", "v2.2")
	def alphaNumeric = letterOrDigit
	/**
	 * Accepts positive integers and decimal numbers
	 */
	@deprecated("Renamed to .positiveNumber", "v2.2")
	def decimalPositive = positiveNumber
	/**
	 * Accepts any integer or decimal number
	 */
	@deprecated("Renamed to .number", "v2.2")
	def decimal = number
	/**
	 * Accepts any character that appears in a decimal number
	 */
	@deprecated("Renamed to .numberPart", "v2.2")
	def decimalParts = numberPart
	/**
	 * Accepts any character that accepts in a positive decimal number
	 */
	@deprecated("Renamed to positiveNumberPart", "v2.2")
	def decimalPositiveParts = positiveNumberPart
	/**
	 * Accepts any character that appears in an integer (positive or negative)
	 */
	@deprecated("Renamed to .integerPart", "v2.2")
	def numericParts = integerPart
	@deprecated("Renamed to .parentheses", "v2.3")
	def parenthesis = parentheses
	
	
	// IMPLICIT ----------------------------
	
	implicit def stringToRegex(s: String): Regex = Regex(s)
	
	
	// OTHER    ----------------------------
	
	/**
	  * Creates a regex that accepts any of the specified characters. You don't need to worry about regular expressions
	  * inside the string, since they are all escaped
	  * @param chars A group of escaped characters
	  * @return A new regex
	  */
	def anyOf(chars: String) = Regex(s"[\\Q$chars\\E]")
	/**
	  * @param chars A group fo characters that are not allowed.
	 *              All specified characters are escaped,
	 *              so you don't need to worry about accidental regular expressions.
	  * @return A regular expression that accepts all except the specified characters
	  */
	def noneOf(chars: String) = !anyOf(chars)
	
	/**
	  * @param char Character in regular expression
	  * @return A regular expression where that character has been "escaped" to make sure it is
	  *         treated as a character and not an expression
	  */
	def escape(char: Char) = Regex(s"\\$char")
	
	
	// NESTED   ----------------------
	
	/**
	 * Used for constructing matcher-based iterators
	 * @param regex The regular expression used (recorded for debugging)
	 * @param input The input string (recorded for debugging)
	 * @param matcher The pattern matcher used
	 */
	class MatchesIteratorFactory(regex: String, input: String, matcher: Matcher)
	{
		/**
		 * @return An iterator that yields all regex start indices inside the input string
		 */
		def startIndices = apply { _.start() }
		/**
		 * @return An iterator that yields all regex end indices (exclusive) inside the input string
		 */
		def endIndices = apply { _.end() }
		/**
		 * @return An iterator that yields all regex match ranges (exclusive) inside the input string
		 */
		def ranges = apply { m => m.start() until m.end() }
		/**
		 * @return An iterator that yields all regex match values from the input string
		 */
		def matches = apply { _.group() }
		/**
		 * @return An iterator that yields all regex match values from the input, including the matched ranges
		 */
		def matchedRanges = apply { m => (m.group(), m.start() until m.end()) }
		/**
		 * @return An iterator that yields all indices where a regular expression match either starts or ends
		 */
		def breaks = apply { m => Pair(m.start(), m.end()) }.flatten
		
		/**
		 * @param f A function that utilizes a pattern matcher.
		 *          The matcher's find() has yielded true before 'f' is called.
		 * @tparam A Result type of 'f'
		 * @return An iterator that yields all 'f' results, one for each find() success.
		 */
		def apply[A](f: Matcher => A): Iterator[A] = new MatcherIterator[A](regex, input, matcher)(f)
	}
	
	private class MatcherIterator[+A](regex: String, input: String, matcher: Matcher)(f: Matcher => A)
		extends Iterator[A]
	{
		// ATTRIBUTES   -------------------
		
		private val findCache = ResettableLazy {
			try { matcher.find() } catch { case e: Error => throw new RegexError(regex, input, e) }
		}
		
		
		// IMPLEMENTED  ------------------
		
		override def hasNext = findCache.value
		
		override def next() = {
			if (findCache.pop())
				try { f(matcher) } catch { case e: Error => throw new RegexError(regex, input, e) }
			else
				throw new NoSuchElementException("Calling .next() after the end of this iterator")
		}
	}
}

/**
  * This is a simple wrapper for a regular expression with some utility methods
  * @author Mikko Hilpinen
  * @since 1.5.2019, v1+
  * @param string A regular expression
  */
// TODO: Add support for atomic groups (?>...) -meaning "first mach of any of these"
case class Regex(string: String) extends MaybeEmpty[Regex]
{
	// ATTRIBUTES	----------------
	
	/**
	 * A matching pattern based on this regular expression
	 */
	lazy val pattern = Pattern.compile(string)
	
	
	// COMPUTED	--------------------
	
	/**
	 * @return Inverted version of this regex
	 */
	def unary_! = {
		if (string.startsWith("(?!") && string.endsWith(")"))
			Regex(string.substring(3, string.length - 1))
		else if (string.startsWith("(?!") && string.endsWith("$).*")) {
			val dropCount = if (string.startsWith("(?!(?:")) 6 else 3
			Regex(string.substring(dropCount, string.length - 4))
		}
		else if (hasBrackets) {
			if (string.startsWith(Pattern.quote("[^")))
				Regex(s"[${ string.substring(2) }")
			else
				Regex(s"[^${ string.substring(1) }")
		}
		else if (string.endsWith("}") || string.endsWith("*") || string.endsWith("?") || string.endsWith("+") ||
			unbracketableChars.exists { string.contains(_) })
			Regex(s"(?!$string$$).*")
		else
			Regex(s"[^$string]")
		/*
		else
			Regex(s"(?!(?:$string)$$).*")
		 */
	}
	
	/**
	  * @return Whether this regex is defined (non-empty)
	  */
	def isDefined = !isEmpty
	
	/**
	  * @return Whether this regex is inside braces [...]
	  */
	def hasBrackets = {
		if (isDefined && string.startsWith("[") && string.endsWith("]")) {
			// Makes sure the regex is not just a group of braced groups
			val inside = string.substring(1, string.length - 1)
			val firstStart = inside.indexOf('[')
			if (firstStart >= 0)
				firstStart < inside.indexOf(']')
			else
				true
		}
		else
			false
	}
	
	/**
	  * @return A copy of this regex without outside braces
	  */
	def withoutBrackets = if (hasBrackets) Regex(string.substring(1, string.length - 1)) else this
	/**
	  * @return A copy of this regex with outside braces
	  */
	def withinBrackets = if (hasBrackets) this else Regex(s"[$string]")
	@deprecated("Renamed to .withinBrackets", "v2.5")
	def withBraces = withinBrackets
	/**
	  * @return A version of this regex wrapped within parenthesis
	  */
	def withinParentheses = Regex(s"($string)")
	@deprecated("Renamed to withinParentheses", "v2.5")
	def withinParenthesis = withinParentheses
	
	/**
	  * @return This regex in sequence 0-n times
	  */
	def anyTimes = if (isEmpty || string.endsWith("*")) this else Regex(s"$string*")
	/**
	  * @return This regex in sequence one or more times
	  */
	def oneOrMoreTimes = if (isEmpty || string.endsWith("+")) this else Regex(s"$string+")
	/**
	  * @return This regex either 0 or exactly 1 times
	  */
	def noneOrOnce = if (isEmpty || string.endsWith("?")) this else Regex(s"$string?")
	
	/**
	  * @return A copy of this regular expression that ignores results within quotations
	  */
	def ignoringQuotations = this + "(?=([^\\\"]*\\\"[^\\\"]*\\\")*[^\\\"]*$)"
	/**
	  * @return A copy of this regular expression that ignores results within parentheses - Doesn't handle nested
	  *         parentheses properly, however
	  */
	def ignoringParentheses = ignoringWithin('(', ')')
	
	
	// IMPLEMENTED	----------------
	
	override def self: Regex = this
	
	override def isEmpty = string.isEmpty
	
	override def toString = string
	
	
	// OTHER	----------------
	
	/**
	  * @param another Another regex
	  * @return This regex followed by another regex
	  */
	def +(another: Regex) = Regex(s"$string${ another.string }")
	
	/**
	  * @param more Another regex
	  * @return A regex that accepts this regex or the other regex
	  */
	def ||(more: Regex) = {
		if (more.isEmpty)
			this
		else if (isEmpty)
			more
		else if (hasBrackets && more.hasBrackets)
			(withoutBrackets + more.withoutBrackets).withinBrackets
		else
			Regex(s"$string|${ more.string }")
	}
	
	/**
	  * @param multiplier A multiplier
	  * @return This regular expression repeated that many times
	  */
	def *(multiplier: Int) = times(multiplier)
	/**
	  * @param range Range that determines how many times this regular expression may repeat
	  * @return This regular expression repeated 'a' to 'b' times, where 'a' and 'b' are range ends.
	  */
	def *(range: Range) = times(range)
	
	/**
	 * @param another Another regex
	 * @return This regex followed by another regex
	 */
	def followedBy(another: Regex) = this + another
	
	/**
	 * @param n A number
	 * @return This regex 'n' times in sequence
	 */
	def times(n: Int) = Regex(s"$string{$n}")
	/**
	 * @param range A range
	 * @return This regex 'range' times in sequence
	 */
	@throws[IllegalArgumentException]("If the specified range is empty")
	def times(range: Range): Regex = {
		if (range.nonEmpty) {
			if (range hasSize 1)
				times(range.head)
			else
				Regex(s"$string{${range.min},${range.max}}")
		}
		else
			throw new IllegalArgumentException("Empty range")
	}
	/**
	 * @param n The smallest allowed number of consecutive occurrences of this regex
	 * @return A regex that requires at least that many occurrences, but also accepts more
	 */
	def atLeastTimes(n: Int) = Regex(s"$string{$n,}")
	
	/**
	  * Creates a regular expression that ignores results between the specified start and end characters
	  * @param start Starting character
	  * @param end Ending character
	  * @return A regular expression that ignores results between those characters
	  *         (doesn't work properly for nested structures)
	  */
	def ignoringWithin(start: Char, end: Char) = {
		val startRegex = Regex.escape(start)
		val endRegex = Regex.escape(end)
		val notStart = !startRegex
		val notEnd = !endRegex
		
		this + "(?=" + (notStart.anyTimes + startRegex + notEnd.anyTimes + endRegex).withinParentheses
			.anyTimes + Regex.noneOf(s"${ start.toString }$end").anyTimes + "$)"
	}
	
	/**
	  * @param str A string
	  * @return Whether the string matches this regex
	  */
	def apply(str: String) = str.matches(string)
	
	/**
	  * Replaces all occurrences of this regular expression with a string
	  * @param str String to modify
	  * @param replacement A string that this expression is replaced with (call-by-name)
	  * @return Modified string
	  */
	def replaceAll(str: String, replacement: => String): String = replaceAll(str, Lazy { replacement })
	/**
	  * Replaces all occurrences of this regular expression within a string
	  * @param str String to modify
	  * @param replacement A string to replace the possible occurrences of this regular expression (lazy)
	  * @return A modified string
	  */
	// Implementation is based on Matcher.replaceAll(String)
	// The main point of this function is to allow for the lazy initiation of the replacement
	def replaceAll(str: String, replacement: View[String]) = _replaceAll(str) { _ => replacement.value }
	
	/**
	 * Replaces the first match of this regular expression within a string
	 * @param str A string in which the replacement should be made
	 * @param replacement A string that replaces the first element in 'str' that matches this regular expression
	 * @return A modified version of the specified string.
	 *         If this expression didn't match any part of that string, yields that string without any modifications.
	 */
	def replaceFirst(str: String, replacement: => String) = withMatcher(str) { matcher =>
		if (matcher.find())
			s"${ str.take(matcher.start()) }$replacement${ str.drop(matcher.end()) }"
		else
			str
	}
	/**
	 * Replaces all instances within a string where this regular expression doesn't match string contents.
	 * @param str String within which replacement is performed
	 * @param replacement Replacing string (call-by-name, lazily initialized)
	 * @return Copy of the specified string where all non-matching sequences have been replaced
	 *         with the specified string
	 */
	def replaceOthers(str: String, replacement: => String): String = replaceOthers(str, Lazy(replacement))
	/**
	 * Replaces all instances within a string where this regular expression doesn't match string contents.
	 * @param str String within which replacement is performed
	 * @param replacement A view that will yield the replacing string
	 * @return Copy of the specified string where all non-matching sequences have been replaced
	 *         with the specified string
	 */
	def replaceOthers(str: String, replacement: View[String]) = withMatcher(str) { matcher =>
		val resultBuilder = new StringBuilder()
		var lastMatchEnd = 0
		// Finds all matches
		while (matcher.find()) {
			// If there was non-matching area in between, replaces that
			if (matcher.start() > lastMatchEnd)
				resultBuilder ++= replacement.value
			// Adds the matching range
			resultBuilder ++= matcher.group()
			lastMatchEnd = matcher.end()
		}
		// If the end of the string didn't match, replaces it
		if (str.length > lastMatchEnd)
			resultBuilder ++= replacement.value
		
		resultBuilder.result()
	}
	
	/**
	  * @param str A string
	  * @return A version of the string that only contains items NOT accepted by this regex
	  */
	def filterNot(str: String) = replaceAll(str, "")
	/**
	  * @param str A string
	  * @return A version of the string that only contains items accepted by this regex
	  */
	def filter(str: String) = matchesIteratorFrom(str).mkString
	
	/**
	 * @param str A string
	 * @return Number of matches of this regular expression in the specified string
	 */
	def countMatchesIn(str: String) = startIndexIteratorIn(str).size
	
	/**
	 * Modifies each match of this regular expression in a string
	 * @param str String to modify
	 * @param f A function which maps a match of this expression
	 * @return Copy of 'str' where all matches have been mapped using 'f'
	 */
	def mapMatchesIn(str: String)(f: Mutate[String]) = _replaceAll(str) { matcher => f(matcher.group()) }
	
	/**
	 * Extracts the matches of this regex from the specified string, returning both the extracted results and the
	 * remaining string
	 * @param str A string from which to extract this regex's matches
	 * @return Remaining parts of the string that didn't match this regex
	 *         (each separated part is returned as a separate string) + matches of this regex that were found from
	 *         the string.
	 */
	def extract(str: String) = divide(str).divided
	
	/**
	 * @param str A target string
	 * @return Whether this regex / pattern can be found from that string
	 */
	def existsIn(str: String) = withMatcher(str) { _.find() }
	
	/**
	  * Finds the first match for this regex from the specified string
	  * @param str A string
	  * @return The first match from the string
	  */
	def findFirstFrom(str: String) = matchesIteratorFrom(str).nextOption()
	/**
	  * Finds all matches of this regex from a string
	  * @param str A string
	  * @return All matches for this regex
	  */
	def findAllFrom(str: String) = matchesIteratorFrom(str).toVector
	
	/**
	  * @param str A string
	  * @return All (exclusive) character ranges within that string that match this regular expression
	  */
	def rangesFrom(str: String) = rangesIteratorIn(str).toVector
	/**
	  * @param str A string
	  * @return The first (exclusive) range matching this regular expression in that string, if found
	  */
	def firstRangeFrom(str: String) = rangesIteratorIn(str).nextOption()
	
	/**
	 * Splits the specified string using this regex
	 * @param str String to split
	 * @return Target string split by this regex
	 */
	def split(str: String): IndexedSeq[String] = {
		val ranges = rangesFrom(str)
		if (ranges.isEmpty)
			Single(str)
		else {
			val firstPart = str.substring(0, ranges.head.start)
			val middleParts = ranges.paired.map { case Pair(prevRange, nextRange) =>
				str.substring(prevRange.exclusiveEnd, nextRange.start)
			}
			val endPart = str.substring(ranges.last.exclusiveEnd)
			firstPart +: middleParts :+ endPart
		}
	}
	
	/**
	  * Splits the specified string using this regular expression, lazily.
	  * @param str String to split
	  * @return A split result iterator based on the matches of this expression within that string.
	  *         NB: Doesn't contain any empty strings.
	  */
	def splitIteratorIn(str: String) = {
		// Finds pattern breaks (lazily), adds string start and end
		(breakIndexIteratorIn(str).pairedFrom(0) :+ str.length).zipWithIndex
			// Ignores matches and empty parts (because start and end were added)
			.filter { case (range, index) => index % 2 == 0 && range.first != range.second }
			// Converts ranges to substrings
			.map { case (Pair(first, end), _) => str.substring(first, end) }
	}
	
	/**
	  * Divides the specified string into matches and non-matches. Keeps the natural ordering.
	  * All of the specified string will be covered in the result.<br>
	  * For example, dividing "AxBxC" by "x" would yield [L("A"), R("x"), L("B"), R("x"), L("C")]
	  * @param str A string to divide
	  * @return Parts of that string as a Vector.
	  *         Each part is either: Left: A non-matched string part (outside match results) or Right: A match result
	  */
	def divide(str: String) = withMatcher(str) { matcher =>
		val builder = OptimizedIndexedSeq.newBuilder[Either[String, String]]
		var lastEndIndex = 0
		while (matcher.find()) {
			val startIndex = matcher.start()
			val endIndex = matcher.end()
			if (startIndex > lastEndIndex)
				builder += Left(str.substring(lastEndIndex, startIndex))
			builder += Right(str.substring(startIndex, endIndex))
			lastEndIndex = endIndex
		}
		if (str.length > lastEndIndex)
			builder += Left(str.substring(lastEndIndex))
		
		builder.result()
	}
	
	/**
	 * Splits the specified string using this regex. Works much like the standard split operation, except that
	 * this variation doesn't remove the splitting string from the results but instead keeps them at the ends of the
	 * resulting strings where applicable. E.g. splitting "AxBxC" by "x" would yield ["Ax", "Bx", "C"]
	 * @param str A string to split
	 * @return Divided parts of the string
	 */
	def separate(str: String) = withMatcher(str) { matcher =>
		val builder = new VectorBuilder[String]()
		var lastEndIndex = 0
		while (matcher.find())
		{
			val endIndex = matcher.end()
			builder += str.substring(lastEndIndex, endIndex)
			lastEndIndex = endIndex
		}
		if (str.length > lastEndIndex)
			builder.result() :+ str.substring(lastEndIndex)
		else
			builder.result()
	}
	
	/**
	  * @param str A string
	  * @return An iterator that returns pattern match results (substrings) from that string
	  */
	def matchesIteratorFrom(str: String): Iterator[String] = iterate(str).matches
	/**
	  * @param str A string
	  * @return An iterator that returns pattern match ranges within that string
	  */
	def rangesIteratorIn(str: String): Iterator[Range] = iterate(str).ranges
	/**
	 * @param str A string
	 * @return An iterator that yields pattern matches from the specified string.
	 *         Also includes the matched ranges.
	 */
	def matchedRangesIteratorIn(str: String): Iterator[(String, Range)] = iterate(str).matchedRanges
	/**
	  * @param str A string
	  * @return An iterator that returns match start indices (inclusive) within that string
	  */
	def startIndexIteratorIn(str: String): Iterator[Int] = iterate(str).startIndices
	/**
	  * @param str A string
	  * @return An iterator that returns match end indices (exclusive) within that string
	  */
	def endIndexIteratorIn(str: String): Iterator[Int] = iterate(str).endIndices
	/**
	  * @param str A string
	  * @return An iterator that returns each index at which a match either starts or ends.
	  */
	def breakIndexIteratorIn(str: String): Iterator[Int] = iterate(str).breaks
	
	/**
	 * @param str A string to which this expression is applied
	 * @return A factory for accessing various iterator constructors, based on this regex + input string -combo
	 */
	def iterate(str: String) = new MatchesIteratorFactory(this.string, str, pattern.matcher(str))
	
	private def _replaceAll(str: String)(replacement: => Matcher => String) = withMatcher(str) { matcher =>
		val findResultsIterator = Iterator.continually { matcher.find() }.takeWhile(Identity)
		if (findResultsIterator.hasNext) {
			val resultBuffer = new StringBuffer()
			findResultsIterator.foreach { _ => matcher.appendReplacement(resultBuffer, replacement(matcher)) }
			matcher.appendTail(resultBuffer)
			resultBuffer.toString
		}
		else
			str
	}
	
	/**
	 * A function which catches and rethrows errors thrown by a Matcher, proving more helpful error descriptions.
	 * @param input Pattern matcher input
	 * @param f A function executed inside a try catch -block
	 * @tparam A Result type of 'f'
	 * @return Return value of 'f'
	 */
	private def withMatcher[A](input: String)(f: Matcher => A) = {
		try { f(pattern.matcher(input)) }
		catch { case e: Error => throw new RegexError(this.string, input, e) }
	}
}