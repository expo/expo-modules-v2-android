package io.github.expo.modules.v2.core

import io.github.expo.modules.v2.logging.platformLogger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Runs work ahead of time on a background thread. A task must be optional, as it may never run, and
 * must not touch the JavaScript runtime or the shared binary buffer, which belong to the JS thread.
 */
object Preloader {
  private val queue = PreloadQueue()

  /** Queues [task] to run on the preload thread. [name] identifies it in the log when it fails. */
  fun preload(name: String, task: () -> Unit) {
    queue.enqueue(name, task)
  }

  /**
   * Waits until every task queued so far has finished. Returns false if [timeout] elapsed first.
   * For tests and benchmarks: production code never waits for a task.
   */
  fun awaitIdle(timeout: Duration = 5.seconds): Boolean {
    return queue.awaitIdle(timeout)
  }
}

/** The queue behind [Preloader], separate so that tests can make their own. */
internal class PreloadQueue(
  threadName: String = "expo-modules-v2-preload",
  // Not a `Duration`: the JS thread would load its classes here, which takes longer than starting
  // the thread.
  keepAliveMillis: Long = 2_000,
) {
  typealias Task = () -> Unit

  // No core thread and at most one: the executor starts a thread for the first task, runs the queue
  // in order, and lets the thread end once it has been idle for [keepAliveMillis].
  private val executor = ThreadPoolExecutor(
    0,
    1,
    keepAliveMillis,
    TimeUnit.MILLISECONDS,
    LinkedBlockingQueue(),
  ) { runnable ->
    Thread(runnable, threadName)
      .apply { isDaemon = true }
  }

  fun enqueue(name: String, task: Task) {
    try {
      execute {
        task.runSafe(name)
      }
    } catch (throwable: Throwable) {
      platformLogger.warn("Could not queue the preload task '$name'", throwable)
    }
  }

  fun awaitIdle(timeout: Duration): Boolean {
    // One thread runs the queue in order, so a marker queued now runs after every task before it.
    val marker = CountDownLatch(1)
    try {
      execute {
        marker.countDown()
      }
    } catch (_: Throwable) {
      return false
    }
    return marker.await(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)
  }

  private fun Task.runSafe(name: String) {
    runCatching { invoke() }
      .onFailure { platformLogger.warn("The preload task '$name' failed", it) }
  }

  private fun execute(task: Task) {
    executor.execute { task.invoke() }
  }
}
