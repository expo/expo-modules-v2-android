package io.github.expo.modules.v2.core

import io.github.expo.modules.v2.logging.platformLogger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Runs work ahead of time on a background thread, so the thread that would otherwise do it first -
 * usually the JS thread while the app starts - finds it done.
 *
 * Meant for work that is lazy anyway: loading and initializing classes by touching an API and
 * dropping the result, or filling a lazy value with what its first reader would put there. The
 * thread that needs the work never waits for a task to be scheduled; it runs the same lazy path
 * itself, and at worst waits on the lock of a value a task is already filling.
 *
 * So a task MUST be optional: the code it warms works the same whether the task ran, is running or
 * never runs. It must be safe to race with the thread it works for, and it must not touch a
 * `jsi::Runtime` or the shared binary buffer, which belong to the JS thread.
 *
 * Tasks run one at a time, in the order they were handed in. A task that throws is logged and the
 * next one runs - the thread it worked for meets the same failure on its own path, where it is
 * reported properly. The thread is started for the first task and ends once the queue has been empty
 * for a while.
 *
 * Nothing runs on a device with a single processor, where the thread would only take time from the
 * one it works for, or when the [DISABLED_PROPERTY] system property is `true`. Tasks are then
 * dropped, and each value is computed by its first reader as it was without the preloader.
 */
object Preloader {
  /** Set this system property to `true` to drop every task instead of running it. */
  const val DISABLED_PROPERTY = "expo.modules.v2.preloader.disabled"

  private val queue = PreloadQueue(
    enabled = !java.lang.Boolean.getBoolean(DISABLED_PROPERTY) &&
      Runtime.getRuntime().availableProcessors() > 1,
  )

  /** Whether tasks run at all. See [Preloader]. */
  val isEnabled: Boolean
    get() = queue.enabled

  /** Queues [task] to run on the preload thread. [name] identifies it in the log when it fails. */
  fun preload(name: String, task: () -> Unit) = queue.enqueue(name, task)

  /**
   * Waits until every task queued so far has finished. Returns false if [timeout] elapsed first.
   * For tests and benchmarks: production code never waits for a task.
   */
  fun awaitIdle(timeout: Duration = 5.seconds): Boolean = queue.awaitIdle(timeout)
}

/** The queue behind [Preloader], separate so that tests can make their own. */
internal class PreloadQueue(
  val enabled: Boolean,
  threadName: String = "expo-modules-v2-preload",
  keepAlive: Duration = 2.seconds,
) {
  // No core thread and at most one: the executor starts a thread for the first task, runs the queue
  // in order, and lets the thread end once it has been idle for [keepAlive].
  private val executor = ThreadPoolExecutor(
    0,
    1,
    keepAlive.inWholeMilliseconds,
    TimeUnit.MILLISECONDS,
    LinkedBlockingQueue(),
  ) { runnable ->
    Thread(runnable, threadName).apply { isDaemon = true }
  }

  fun enqueue(name: String, task: () -> Unit) {
    if (!enabled) {
      return
    }
    try {
      executor.execute { run(name, task) }
    } catch (throwable: Throwable) {
      // The platform can refuse threads (some sandboxes do). The task is optional, so it is dropped
      // and its work is done by whoever needs it first.
      platformLogger.warn("Could not queue the preload task '$name'", throwable)
    }
  }

  fun awaitIdle(timeout: Duration): Boolean {
    if (!enabled) {
      return true
    }
    // One thread runs the queue in order, so a marker queued now runs after every task before it.
    val marker = CountDownLatch(1)
    try {
      executor.execute { marker.countDown() }
    } catch (_: Throwable) {
      return false
    }
    return marker.await(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)
  }

  private fun run(name: String, task: () -> Unit) {
    try {
      task()
    } catch (throwable: Throwable) {
      platformLogger.warn("The preload task '$name' failed", throwable)
    }
  }
}
