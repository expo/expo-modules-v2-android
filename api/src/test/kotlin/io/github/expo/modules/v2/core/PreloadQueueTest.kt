package io.github.expo.modules.v2.core

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PreloadQueueTest {
  @Test
  fun `tasks run in order, on a thread of their own`() {
    val queue = PreloadQueue(threadName = "preload-test")
    val ran = Collections.synchronizedList(mutableListOf<String>())
    val threads = Collections.synchronizedSet(mutableSetOf<Thread>())

    for (name in listOf("first", "second", "third")) {
      queue.enqueue(name) {
        threads += Thread.currentThread()
        ran += name
      }
    }

    assertTrue(queue.awaitIdle(5.seconds))
    assertEquals(listOf("first", "second", "third"), ran)
    val thread = threads.single()
    assertNotSame(Thread.currentThread(), thread)
    assertEquals("preload-test", thread.name)
    assertTrue(thread.isDaemon)
  }

  @Test
  fun `a task that throws does not stop the ones after it`() {
    val queue = PreloadQueue()
    var ranAfter = false

    queue.enqueue("failing") { error("boom") }
    queue.enqueue("after") { ranAfter = true }

    assertTrue(queue.awaitIdle(5.seconds))
    assertTrue(ranAfter)
  }

  @Test
  fun `the thread ends once idle and a new one picks up later tasks`() {
    val queue = PreloadQueue(keepAliveMillis = 50)
    var first: Thread? = null
    var second: Thread? = null

    queue.enqueue("first") { first = Thread.currentThread() }
    assertTrue(queue.awaitIdle(5.seconds))
    first!!.join(5_000)
    assertEquals(false, first!!.isAlive)

    queue.enqueue("second") { second = Thread.currentThread() }
    assertTrue(queue.awaitIdle(5.seconds))
    assertNotSame(first, second)
  }

  @Test
  fun `tasks that come while the thread waits run on that same thread`() {
    val queue = PreloadQueue(keepAliveMillis = 5_000)
    val threads = Collections.synchronizedSet(mutableSetOf<Thread>())

    repeat(3) {
      queue.enqueue("task $it") { threads += Thread.currentThread() }
      assertTrue(queue.awaitIdle(5.seconds))
    }

    assertEquals(1, threads.size)
  }

  @Test
  fun `a task that leaves its thread interrupted does not stop later ones`() {
    val queue = PreloadQueue()
    var ranAfter = false

    queue.enqueue("interrupting") { Thread.currentThread().interrupt() }
    assertTrue(queue.awaitIdle(5.seconds))
    Thread.sleep(20)
    queue.enqueue("after") { ranAfter = true }

    assertTrue(queue.awaitIdle(5.seconds))
    assertTrue(ranAfter)
  }

  @Test
  fun `a task can queue another one`() {
    val queue = PreloadQueue()
    val inner = CountDownLatch(1)

    queue.enqueue("outer") { queue.enqueue("inner") { inner.countDown() } }

    assertTrue(inner.await(5, TimeUnit.SECONDS))
  }

  @Test
  fun `no task is lost while threads keep ending`() {
    // Without a keep-alive the thread ends whenever the queue is empty, right as tasks arrive.
    val queue = PreloadQueue(keepAliveMillis = 0)
    val ran = AtomicInteger()

    val producers = List(4) {
      thread { repeat(2_000) { queue.enqueue("task") { ran.incrementAndGet() } } }
    }
    producers.forEach { it.join() }

    assertTrue(queue.awaitIdle(20.seconds))
    assertEquals(8_000, ran.get())
  }
}
