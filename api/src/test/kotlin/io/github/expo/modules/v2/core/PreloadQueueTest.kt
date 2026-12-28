package io.github.expo.modules.v2.core

import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PreloadQueueTest {
  @Test
  fun `tasks run in order, on a thread of their own`() {
    val queue = PreloadQueue(enabled = true, threadName = "preload-test")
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
    val queue = PreloadQueue(enabled = true)
    var ranAfter = false

    queue.enqueue("failing") { error("boom") }
    queue.enqueue("after") { ranAfter = true }

    assertTrue(queue.awaitIdle(5.seconds))
    assertTrue(ranAfter)
  }

  @Test
  fun `a disabled queue drops its tasks`() {
    val queue = PreloadQueue(enabled = false)
    var ran = false

    queue.enqueue("dropped") { ran = true }

    assertTrue(queue.awaitIdle(5.seconds))
    assertEquals(false, ran)
  }

  @Test
  fun `the thread ends once idle and a new one picks up later tasks`() {
    val queue = PreloadQueue(enabled = true, keepAlive = 0.05.seconds)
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
}
