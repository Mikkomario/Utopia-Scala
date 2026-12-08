package utopia.flow.test.async

import utopia.flow.async.AsyncExtensions._
import utopia.flow.async.process
import utopia.flow.async.process.Delay
import utopia.flow.test.TestContext._
import utopia.flow.time.TimeExtensions._

import scala.concurrent.Future

/**
 * Tests future race feature
 * @author Mikko Hilpinen
 * @since 11.11.2019, v1.6.1+
 */
object FutureRaceTest extends App
{
	val immediate = Future { 1 }
	immediate.waitFor()
	
	val short = Delay(1.seconds) { 2 }
	val long = process.Delay(3.seconds) { 3 }
	
	// Case 1: first one completed already
	assert(immediate.raceWith(short, failFast = false).waitFor().get == 1)
	assert(short.raceWith(immediate, failFast = false).waitFor().get == 1)
	
	// Case 2: Waiting for two futures
	assert(short.raceWith(long, failFast = false).waitFor().get == 2)
	
	println("Success!")
}
