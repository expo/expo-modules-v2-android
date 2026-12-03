package io.github.expo.modules.v2.views

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.binary.newSharedView
import io.github.expo.modules.v2.binary.rewind

/**
 * PROTOTYPE. Kotlin's end of the native props queue (`expo-modules-v2/views/ViewPropsQueue.h`).
 *
 * The committing thread only copies the encoded props of a view into that queue, and gets their
 * handle from it. One native worker thread takes the queued items in order and calls [decodeBatch],
 * which has each item's decoder build the props object and put it in [ViewPropsStage] under the
 * item's handle.
 */
@CalledFromNative(by = "expo-modules-v2/jni/JViewPropsQueue.h")
internal object ViewPropsQueue {
  /**
   * The decoders, by the id native code sends with each item. Replaced, never changed, so the worker
   * reads it without a lock.
   */
  @Volatile
  private var decoders = arrayOf<ViewPropsDecoder<*>>()

  /**
   * The id of [decoder] in the queue's items. A decoder keeps its id, and its place here, for the
   * life of the process: a queued item can outlive the native codec that made it, and a decoder is
   * one stateless object for each view type.
   */
  @JvmStatic
  @Synchronized
  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/jni/JViewPropsQueue.h")
  private fun register(decoder: Any): Int {
    val known = decoders.indexOfFirst { it === decoder }
    if (known >= 0) {
      return known
    }
    decoders += decoder as ViewPropsDecoder<*>
    return decoders.size - 1
  }

  /**
   * Decodes what the worker thread's bridge buffer holds, [length] bytes in the layout
   * `ViewPropsQueue::decode` writes:
   *
   *   items x { handle: i64, base: i64, decoder: i32, count: i32, length: i32, payload },
   *   released x handle: i64
   *
   * where `payload` is the `count` entries `ViewPropsCodec::stage` wrote, `length` bytes. The released
   * handles are stage entries whose Fabric props are gone. They come after the items, which can build
   * on them.
   */
  @JvmStatic
  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/jni/JViewPropsQueue.h")
  private fun decodeBatch(items: Int, released: Int, length: Int) {
    val buf = sharedView().rewind(length)
    val decoders = decoders
    repeat(items) {
      val handle = buf.getLong()
      val baseHandle = buf.getLong()
      val decoder = decoders[buf.getInt()]
      val count = buf.getInt()
      val payloadLength = buf.getInt()
      val next = buf.position + payloadLength
      decoder.stageQueued(handle, baseHandle, count, buf)
      // Also after a decoder that failed part of the way through its payload.
      buf.position = next
    }
    repeat(released) {
      ViewPropsStage.release(buf.getLong())
    }
  }

  private class ThreadView(val thread: Thread, val buf: BinaryBuffer)

  /**
   * A view of the worker thread's bridge buffer, made once: the bridge buffer of a thread never
   * moves, so [decodeBatch] only rewinds it. There is one worker; the thread check keeps a call from
   * any other thread correct.
   */
  private var view: ThreadView? = null

  private fun sharedView(): BinaryBuffer {
    val thread = Thread.currentThread()
    val last = view
    if (last != null && last.thread === thread) {
      return last.buf
    }
    return ThreadView(thread, BinaryBuffer.newSharedView()).also { view = it }.buf
  }
}
