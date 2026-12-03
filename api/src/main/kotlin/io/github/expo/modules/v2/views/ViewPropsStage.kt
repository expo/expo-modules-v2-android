package io.github.expo.modules.v2.views

/**
 * PROTOTYPE. The props objects of every view, by handle, from the worker thread that builds them to
 * the mount that reads them.
 *
 * Native code makes the handle when the committing thread queues the props of a view
 * (`expo-modules-v2/views/ViewPropsQueue.h`), and sends it to the UI thread in the raw props. The
 * worker thread [put]s the props object it built under that handle, in the order the handles were
 * made. The UI thread asks for the object with [await]. Native code [release]s a handle when the
 * Fabric props that carry it are freed, so an object lives as long as those props.
 *
 * A handle is a count that only grows, so it is never reused: a stale handle never finds a newer
 * object. It also tells a handle that is still queued from one that was released: the first is above
 * the last handle the worker put. Handles stay below 2^53, so they are exact as the doubles a
 * `ReadableNativeMap` holds.
 *
 * Every call holds one lock for a few array accesses: two threads use it, and rarely at once.
 */
object ViewPropsStage {
  /**
   * How long [await] waits for the worker. The worker needs microseconds for each view, so only a
   * worker that stopped gets near this. Short enough to stay clear of an ANR.
   */
  internal var awaitTimeoutMillis = 2_000L

  // `wait` and `notifyAll` need the Java type.
  @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
  private val lock = Object()

  // An open-addressing table from handle to props. 0 marks a free slot: no handle is 0.
  private var keys = LongArray(256)
  private var values = arrayOfNulls<Any>(256)
  private var shift = Long.SIZE_BITS - 8
  private var count = 0

  /** The highest handle the worker put: handles above it are still queued. */
  private var decodedUpTo = 0L

  private var waiters = 0

  /** The lowest handle a thread waits for, so a [put] below it wakes nobody. */
  private var wakeAt = Long.MAX_VALUE

  /** An [await] timed out. Until the worker puts something again, no other call waits for it. */
  private var stalled = false

  /**
   * Keeps [props] under [handle] until [release]. The worker thread calls it with handles in the order
   * native code made them.
   */
  fun put(handle: Long, props: Any) {
    require(handle > 0L) { "A handle is positive" }
    synchronized(lock) {
      if ((count + 1) * 2 > keys.size) {
        grow()
      }
      insert(handle, props)
      if (handle > decodedUpTo) {
        decodedUpTo = handle
      }
      stalled = false
      if (waiters > 0 && handle >= wakeAt) {
        wakeAt = Long.MAX_VALUE
        lock.notifyAll()
      }
    }
  }

  /** The props of [handle], or null when it is released or still queued. Never waits. */
  fun get(handle: Long): Any? = synchronized(lock) {
    val index = indexOf(handle)
    if (index < 0) null else values[index]
  }

  /**
   * The props of [handle], or null once it is released. When the handle is still queued, waits for the
   * worker to put it.
   *
   * It waits, and does not decode on the calling thread, because the queue has an order: the props
   * build on those queued before them, so the caller would have to decode all of those too, and take
   * the queue from the worker to do it. The worker is already on them, so the wait is the shorter way.
   * After [awaitTimeoutMillis] it logs and returns null: the view keeps the props it has, and the next
   * commit of the view sends the handle again.
   */
  fun await(handle: Long): Any? = synchronized(lock) {
    var index = indexOf(handle)
    if (index < 0 && handle > decodedUpTo && !stalled) {
      waitFor(handle)
      index = indexOf(handle)
    }
    if (index < 0) null else values[index]
  }

  /** Drops the props of [handle]. A handle released already, or never put, is ignored. */
  fun release(handle: Long) = synchronized(lock) {
    val index = indexOf(handle)
    if (index >= 0) {
      removeAt(index)
    }
  }

  /** How many props objects are kept. */
  val size: Int
    get() = synchronized(lock) { count }

  /** Call with [lock] held. Returns when [handle] is no longer queued, or the timeout passed. */
  private fun waitFor(handle: Long) {
    val deadline = System.nanoTime() + awaitTimeoutMillis * NANOS_IN_MILLI
    waiters++
    try {
      while (decodedUpTo < handle) {
        val left = deadline - System.nanoTime()
        if (left <= 0) {
          stalled = true
          System.err.println(
            "[ExpoModulesCore] View props $handle were not decoded in $awaitTimeoutMillis ms: " +
              "the view keeps the props it has"
          )
          return
        }
        if (handle < wakeAt) {
          wakeAt = handle
        }
        lock.wait(left / NANOS_IN_MILLI, (left % NANOS_IN_MILLI).toInt())
      }
    } finally {
      waiters--
    }
  }

  /**
   * The slot a handle starts its search from. Handles come in sequence, and views keep some of them
   * for long, so the low bits alone would pile new handles onto old ones: the multiplication spreads
   * them (Fibonacci hashing).
   */
  private fun home(handle: Long): Int = ((handle * -7046029254386353131L) ushr shift).toInt()

  /** The slot of [handle], or -1. */
  private fun indexOf(handle: Long): Int {
    if (handle == 0L) {
      return -1
    }
    val mask = keys.size - 1
    var index = home(handle)
    while (true) {
      val key = keys[index]
      if (key == handle) {
        return index
      }
      if (key == 0L) {
        return -1
      }
      index = (index + 1) and mask
    }
  }

  private fun insert(handle: Long, props: Any) {
    val mask = keys.size - 1
    var index = home(handle)
    while (keys[index] != 0L && keys[index] != handle) {
      index = (index + 1) and mask
    }
    if (keys[index] == 0L) {
      count++
    }
    keys[index] = handle
    values[index] = props
  }

  /** Frees the slot [index], and moves back the entries after it that a search would now miss. */
  private fun removeAt(index: Int) {
    val mask = keys.size - 1
    var free = index
    var next = index
    while (true) {
      next = (next + 1) and mask
      val key = keys[next]
      if (key == 0L) {
        break
      }
      // An entry stays when its home is after the free slot, on the way round to where it is.
      val home = home(key)
      val stays = if (free <= next) home in (free + 1)..next else home > free || home <= next
      if (!stays) {
        keys[free] = key
        values[free] = values[next]
        free = next
      }
    }
    keys[free] = 0L
    values[free] = null
    count--
  }

  private fun grow() {
    val oldKeys = keys
    val oldValues = values
    keys = LongArray(oldKeys.size * 2)
    values = arrayOfNulls(oldKeys.size * 2)
    shift--
    count = 0
    for (i in oldKeys.indices) {
      if (oldKeys[i] != 0L) {
        insert(oldKeys[i], oldValues[i]!!)
      }
    }
  }

  private const val NANOS_IN_MILLI = 1_000_000L
}
