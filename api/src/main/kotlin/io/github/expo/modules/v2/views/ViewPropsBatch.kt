package io.github.expo.modules.v2.views

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.binary.newSharedView
import io.github.expo.modules.v2.logging.platformLogger

/**
 * Decodes the props of many views in one call from native code.
 *
 * Staging the props of each view with its own JNI call into Kotlin interleaves the JS engine, React
 * Native's C++ and ART for every view of a commit, and measured on ART that costs the whole JS thread
 * its CPU efficiency (instructions per cycle) far beyond the call's own instructions. Native code
 * instead encodes a commit's props into a batch, hands out handles it reserved ([reserve]), and decodes
 * the batch before the commit mounts ([decode]).
 */
@CalledFromNative(by = "expo-modules-v2/views/ViewPropsBatch.cpp")
object ViewPropsBatch {
  private val decoders = ArrayList<ViewPropsDecoder<*>>()

  /** Gives [decoder] the id batches name it by, or -1 when it can't decode in batches. */
  @JvmStatic
  fun register(decoder: Any): Int = synchronized(decoders) {
    val typed = decoder as ViewPropsDecoder<*>
    if (!typed.supportsBatch) {
      return -1
    }
    decoders.add(typed)
    decoders.size - 1
  }

  /** [count] handles whose props a later [decode] fills. */
  @JvmStatic
  fun reserve(count: Int): LongArray = ViewPropsStage.reserve(count)

  /**
   * Decodes [recordCount] records from the calling thread's bridge buffer, then releases the
   * [releasedCount] handles after them. A record is `decoder: i32, base: i64, target: i64,
   * length: i32, payload: length bytes`, the payload as one view's `decode` reads it.
   */
  @JvmStatic
  fun decode(recordCount: Int, payloadLength: Int, releasedCount: Int) {
    val buf = BinaryBuffer.newSharedView()
    buf.position = 0
    // The released handles follow the records, each an `i64`.
    buf.limit = payloadLength + releasedCount * Long.SIZE_BYTES
    val decoders = synchronized(this.decoders) { this.decoders.toTypedArray() }
    repeat(recordCount) {
      val id = buf.getInt()
      val base = buf.getLong()
      val target = buf.getLong()
      val length = buf.getInt()
      val start = buf.position
      try {
        val decoder = decoders[id]
        val input = ViewPropsInput.acquire()
        input.batchStart = start
        input.batchTarget = target
        if (decoder.decodeBatched(base, length, 0, 0) == 0L) {
          // No prop changed: the target stands for the props of its base.
          ViewPropsStage.fillUnchanged(target, decoder.baseOf(base), base)
        }
      } catch (error: Throwable) {
        platformLogger.error("Props of a batched view were not decoded", error)
      }
      buf.position = start + length
    }
    ViewPropsStage.releaseFrom(buf, releasedCount)
  }
}
