package utopia.flow.test.async

import utopia.flow.async.AsyncExtensions._
import utopia.flow.async.context.TwoThreadBuffer
import utopia.flow.async.process.Wait
import utopia.flow.time.TimeExtensions._
import utopia.flow.util.UncertainNumber

import scala.concurrent.Future

/**
  * Tests the [[utopia.flow.async.context.TwoThreadBuffer]] class
  * @author Mikko Hilpinen
  * @since 14.11.2023, v2.3
  */
object TwoThreadBufferTest extends App
{
	import utopia.flow.test.TestContext._
	
	// Creates the buffer
	println("Starting...")
	val buffer = new TwoThreadBuffer[Int](3)
	
	assert(!buffer.asInput.immediately.hasNext)
	assert(buffer.isCurrentlyEmpty)
	
	// Queues hasNext (output stuck)
	println("Queues hasNext...")
	val hasNext1 = Future { buffer.asInput.hasNext }
	Wait(1.0.seconds)
	
	assert(hasNext1.isEmpty)
	assert(buffer.asOutput.immediately.hasCapacity)
	assert(buffer.isNotCurrentlyFull)
	assert(buffer.isCurrentlyEmpty)
	
	// Appends 3 items
	println("Appends 3 items")
	buffer.asOutput.push(Vector(1, 2, 3))
	
	assert(buffer.asOutput.immediately.isFull)
	assert(buffer.isCurrentlyFull)
	assert(buffer.isNotCurrentlyEmpty)
	
	Wait(1.0.seconds)
	assert(hasNext1.isCompleted)
	assert(hasNext1.waitFor().get)
	
	// Reads the items one by one
	println("Reads the 3 items")
	assert(buffer.asInput.next() == 1)
	
	assert(buffer.asOutput.immediately.hasCapacity)
	assert(buffer.isNotCurrentlyFull)
	
	assert(buffer.asInput.next() == 2)
	assert(buffer.asInput.next() == 3)
	
	assert(!buffer.asInput.immediately.hasNext)
	
	// Queues next item read (output stuck)
	println("Queues read 4")
	val next4 = Future { buffer.asInput.next() }
	Wait(1.0.seconds)
	
	assert(next4.isEmpty)
	
	// Adds one item to the buffer
	println("Appends 4th item")
	buffer.asOutput.push(4)
	
	Wait(1.0.seconds)
	assert(next4.isCompleted)
	assert(next4.waitFor().get == 4)
	
	// Overfills the buffer by 2 (input stuck)
	println("Attempts to overfill the buffer")
	val push5to9 = Future { buffer.asOutput.push(Vector(5, 6, 7, 8, 9)) }
	Wait(1.0.seconds)
	
	assert(push5to9.isEmpty)
	assert(buffer.isCurrentlyFull)
	assert(buffer.asInput.immediately.size == 3)
	
	// Reads one element (input still stuck)
	println("Reads one element")
	assert(buffer.asInput.hasNext)
	assert(buffer.asInput.next() == 5)
	
	Wait(1.0.seconds)
	assert(buffer.asInput.immediately.size == 3)
	assert(push5to9.isEmpty)
	assert(buffer.asOutput.immediately.isFull)
	
	// Reads one element (push completes)
	println("Reads one more element")
	assert(buffer.asInput.next() == 6)
	
	Wait(1.0.seconds)
	assert(push5to9.isCompleted)
	assert(buffer.asInput.immediately.size == 3)
	assert(buffer.isCurrentlyFull)
	
	// Attempts to push immediately and fails
	println("Attempts push")
	assert(buffer.asOutput.immediately.push(10).isDefined)
	
	// Immediately reads 2 elements
	println("Reads 2 elements")
	assert(buffer.asInput.immediately.collectNext(2) == Vector(7, 8))
	
	assert(buffer.asOutput.immediately.availableCapacity == 2)
	assert(buffer.asInput.immediately.size == 1)
	
	// Declares that there will be more input
	println("Declares 1+ more input")
	buffer.asOutput.remainingSize = UncertainNumber.positive
	
	assert((buffer.asInput.sizeEstimate > 1).isCertainlyTrue, buffer.asInput.sizeEstimate)
	
	// Reads the next input
	println("Reads next input")
	assert(buffer.asInput.next() == 9)
	
	assert(buffer.asInput.sizeEstimate.isCertainlyPositive)
	assert(buffer.asInput.immediately.isEmpty)
	
	println(s"Tests hasNext (size estimate = ${buffer.asInput.sizeEstimate}, buffer size = ${buffer.asInput.immediately.size})")
	assert(buffer.asInput.hasNext)
	
	assert(buffer.asInput.sizeEstimate.isCertainlyPositive)
	assert(buffer.asInput.immediately.isEmpty)
	
	// Reads the next input (output stuck)
	println("Reads more input")
	val read10 = Future { buffer.asInput.next() }
	Wait(1.0.seconds)
	
	assert(read10.isEmpty)
	
	// Immediately pushes a value
	println("Pushes")
	assert(buffer.asOutput.immediately.push(10).isEmpty)
	
	Wait(1.0.seconds)
	assert(read10.isCompleted)
	assert(read10.waitFor().get == 10)
	assert(buffer.asInput.sizeEstimate.isPositive.isUncertain)
	
	// Declares that there will be more values
	println("Declares more input for now")
	buffer.asOutput.declareNotClosing()
	
	assert(buffer.isStillFilling.isCertainlyTrue)
	assert(buffer.asInput.hasNext)
	assert(!buffer.asInput.immediately.hasNext)
	
	// Pushes and reads that value + ends declaration of not closing
	println("Processes 1 value, declares maybe input")
	buffer.asOutput.declarePossiblyClosing()
	buffer.asOutput.push(11)
	assert(buffer.asInput.next() == 11)
	
	// Queues hasNext (output stuck)
	println("Queues hasNext")
	val hasNext2 = Future { buffer.asInput.hasNext }
	Wait(1.0.seconds)
	val closeFuture = buffer.closedFuture
	
	assert(hasNext2.isEmpty)
	assert(closeFuture.isEmpty)
	
	// Closes input
	println("Closes input")
	buffer.asOutput.close()
	
	Wait(1.0.seconds)
	assert(hasNext2.isCompleted)
	assert(!hasNext2.waitFor().get)
	assert(closeFuture.isCompleted)
	
	println("Success!")
}
