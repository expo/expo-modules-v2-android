package io.github.expo.modules.v2.views

/**
 * PROTOTYPE. The props objects of every view, by handle, from the commit that builds them to the mount
 * that reads them.
 *
 * The committing thread [put]s the props object it built and sends the handle to the UI thread in the
 * raw props. The UI thread [get]s the object by that handle. Native code [release]s a handle when the
 * Fabric props that carry it are freed, so an object lives as long as those props.
 *
 * A handle is `generation << 32 | slot + 1`: a slot is reused once released, under a new generation,
 * so a stale handle never finds the next object in its slot. Handles stay below 2^53, so they are exact
 * as the doubles a `ReadableNativeMap` holds.
 *
 * Every call holds one lock for a few array accesses: two threads use it, and rarely at once.
 */
object ViewPropsStage {
  private const val GENERATION_MASK = 0xFFFFF

  private val lock = Any()
  private var values = arrayOfNulls<Any>(256)
  private var generations = IntArray(256)
  private var freeSlots = IntArray(256)
  private var freeCount = 0
  private var usedSlots = 0

  /** Keeps [props] until [release], and returns its handle. */
  fun put(props: Any): Long = synchronized(lock) {
    val slot = if (freeCount > 0) {
      freeSlots[--freeCount]
    } else {
      if (usedSlots == values.size) {
        grow()
      }
      usedSlots++
    }
    values[slot] = props
    (generations[slot].toLong() shl 32) or (slot + 1).toLong()
  }

  /** The props of [handle], or null once it is released. */
  fun get(handle: Long): Any? = synchronized(lock) {
    val slot = slotOf(handle)
    if (slot < 0) null else values[slot]
  }

  /** Drops the props of [handle]. A handle released already, or never put, is ignored. */
  fun release(handle: Long) = synchronized(lock) {
    val slot = slotOf(handle)
    if (slot >= 0) {
      values[slot] = null
      generations[slot] = (generations[slot] + 1) and GENERATION_MASK
      freeSlots[freeCount++] = slot
    }
  }

  /** How many props objects are kept. */
  val size: Int
    get() = synchronized(lock) { usedSlots - freeCount }

  private fun slotOf(handle: Long): Int {
    val slot = (handle and 0xFFFFFFFFL).toInt() - 1
    return if (slot in 0 until usedSlots && generations[slot] == (handle ushr 32).toInt()) slot else -1
  }

  private fun grow() {
    val capacity = values.size * 2
    values = values.copyOf(capacity)
    generations = generations.copyOf(capacity)
    freeSlots = freeSlots.copyOf(capacity)
  }
}
