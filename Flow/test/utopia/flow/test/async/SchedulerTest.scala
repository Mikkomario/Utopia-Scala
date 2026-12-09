package utopia.flow.test.async

import utopia.flow.async.process.Wait
import utopia.flow.test.TestContext._
import utopia.flow.time.Now
import utopia.flow.time.TimeExtensions._
import utopia.flow.view.mutable.async.Volatile

import scala.concurrent.Future

/**
 * A light test for the Scheduler class
 * @author Mikko Hilpinen
 * @since 08.12.2026, v2.9
 */
object SchedulerTest extends App
{
	private var start = Now.toInstant
	private var counter = 0
	println("Running SchedulerTest...")
	
	// Tests basic scheduling
	assert(Now < start + 0.2.seconds, (Now - start).toPreciseSeconds)
	scheduler.schedule(start + 0.5.seconds) { counter += 1; Future.unit }
	assert(Now < start + 0.4.seconds, (Now - start).toPreciseSeconds)
	
	Wait(start + 0.4.seconds)
	assert(counter == 0, counter)
	Wait(0.3.seconds)
	assert(counter == 1)
	
	// Tests scheduling multiple events
	start = Now
	counter = 0
	scheduler.schedule(start + 0.3.seconds) { counter += 1; Future.unit }
	scheduler.schedule(start + 0.15.seconds) { counter += 3; Future.unit }
	scheduler.schedule(start + 0.5.seconds) { counter += 5; Future.unit }

	Wait(0.2.seconds)
	assert(counter == 3)
	Wait(0.2.seconds)
	assert(counter == 4)
	Wait(0.2.seconds)
	assert(counter == 9)
	
	// Tests cancellation
	start = Now
	counter = 0
	
	{
		val key = new AnyRef
		scheduler.schedule(start + 0.2.seconds, cancelKey = Some(key)) { counter = -1; Future.unit }
		
		Wait(0.1.seconds)
		assert(counter == 0)
		scheduler.cancel(key)
		
		Wait(0.2.seconds)
		assert(counter == 0)
	}
	
	// Tests variable interval scheduling
	start = Now
	counter = 0
	
	{
		val p = Volatile.eventful.optional(Some(start + 0.2.seconds))
		scheduler.scheduleVariable(p) { counter += 1; Future.unit }
		
		Wait(0.1.seconds)
		assert(counter == 0)
		
		p.setOne(start + 0.4.seconds)
		Wait(0.2.seconds)
		assert(counter == 0)
		
		p.clear()
		Wait(0.2.seconds)
		assert(counter == 0)
		
		p.setOne(start + 0.6.seconds)
		Wait(0.2.seconds)
		assert(counter == 1)
		
		p.setOne(start + 0.8.seconds)
		Wait(0.2.seconds)
		assert(counter == 1)
	}
	
	println("Success!")
}
