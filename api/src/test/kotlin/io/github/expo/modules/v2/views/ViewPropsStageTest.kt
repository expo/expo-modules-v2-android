package io.github.expo.modules.v2.views

import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * PROTOTYPE. The stage alone, with the test in the parts of the native queue (it makes the handles, in
 * order) and of the worker thread (it puts the props).
 */
class ViewPropsStageTest {
  private companion object {
    /** The stage is one for the process, and its handles only grow. */
    var lastHandle = 0L
  }

  private val timeout = ViewPropsStage.awaitTimeoutMillis
  private val staged = mutableListOf<Long>()

  /** Makes a handle, as the native queue does when the committing thread queues props. */
  private fun queue(): Long = (++lastHandle).also { staged += it }

  @AfterTest
  fun tearDown() {
    ViewPropsStage.awaitTimeoutMillis = timeout
    // Also moves the stage past every handle a test queued and never put.
    staged.forEach { ViewPropsStage.put(it, Unit) }
    staged.forEach(ViewPropsStage::release)
  }

  /** Runs [block] on another thread and waits until that thread waits. */
  private fun waiting(block: () -> Unit): Thread = thread(block = block).also {
    val deadline = System.nanoTime() + 10_000_000_000
    while (it.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
      Thread.sleep(1)
    }
    assertEquals(Thread.State.TIMED_WAITING, it.state)
  }

  @Test
  fun `props resolve from their put to their release`() {
    val handle = queue()
    val props = Any()
    val sizeBefore = ViewPropsStage.size

    assertNull(ViewPropsStage.get(handle))
    ViewPropsStage.put(handle, props)
    assertSame(props, ViewPropsStage.get(handle))
    assertSame(props, ViewPropsStage.await(handle))
    assertEquals(sizeBefore + 1, ViewPropsStage.size)

    ViewPropsStage.release(handle)
    assertNull(ViewPropsStage.get(handle))
    assertEquals(sizeBefore, ViewPropsStage.size)
    // Released twice, or never put: ignored.
    ViewPropsStage.release(handle)
    assertEquals(sizeBefore, ViewPropsStage.size)
  }

  @Test
  fun `a released handle resolves to nothing, without a wait, also after newer props`() {
    val stale = queue()
    ViewPropsStage.put(stale, "old")
    ViewPropsStage.release(stale)
    val newer = queue()
    ViewPropsStage.put(newer, "new")

    val start = System.nanoTime()
    assertNull(ViewPropsStage.await(stale))
    assertTrue(System.nanoTime() - start < timeout * 1_000_000 / 2, "a released handle waited")
    assertEquals("new", ViewPropsStage.await(newer))
  }

  @Test
  fun `await waits for a handle that is still queued`() {
    val earlier = queue()
    val handle = queue()
    var result: Any? = null
    val ui = waiting { result = ViewPropsStage.await(handle) }

    // The worker decodes in order. An earlier handle does not end the wait.
    ViewPropsStage.put(earlier, "earlier")
    Thread.sleep(50)
    assertTrue(ui.isAlive)
    ViewPropsStage.put(handle, "props")
    ui.join(10_000)

    assertEquals("props", result)
  }

  @Test
  fun `await gives up after the timeout, and does not wait again until the worker moves`() {
    ViewPropsStage.awaitTimeoutMillis = 50
    val first = queue()
    val second = queue()

    val start = System.nanoTime()
    assertNull(ViewPropsStage.await(first))
    assertTrue(System.nanoTime() - start >= 50 * 1_000_000L, "await returned before the timeout")

    // The worker has stopped: the next view must not block the UI thread for the timeout again.
    ViewPropsStage.awaitTimeoutMillis = 60_000
    assertNull(ViewPropsStage.await(second))

    // The worker moves again, so a wait is worth it again.
    ViewPropsStage.put(first, "first")
    assertEquals("first", ViewPropsStage.await(first))
    var result: Any? = null
    val ui = waiting { result = ViewPropsStage.await(second) }
    ViewPropsStage.put(second, "second")
    ui.join(10_000)
    assertEquals("second", result)
  }

  @Test
  fun `the table keeps every handle through growth and releases`() {
    val random = Random(7)
    val live = HashMap<Long, Any>()
    repeat(20_000) {
      // Mostly puts first, so the table grows; views keep some handles for long.
      if (live.isEmpty() || random.nextInt(100) < 55) {
        val handle = queue()
        val props = Any()
        ViewPropsStage.put(handle, props)
        live[handle] = props
      } else {
        val handle = live.keys.elementAt(random.nextInt(live.size))
        ViewPropsStage.release(handle)
        live -= handle
        assertNull(ViewPropsStage.get(handle))
      }
    }

    assertTrue(live.size > 256, "the table never grew")
    live.forEach { (handle, props) -> assertSame(props, ViewPropsStage.get(handle)) }
    (1..lastHandle).filterNot { it in live }.forEach { assertNull(ViewPropsStage.get(it), "handle $it") }
  }
}
