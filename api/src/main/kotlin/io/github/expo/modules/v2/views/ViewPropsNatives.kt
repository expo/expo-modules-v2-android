package io.github.expo.modules.v2.views

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.nativePointerOf
import io.github.expo.modules.v2.core.ExpoModulesV2
import io.github.expo.modules.v2.jsi.JavaScriptValue

/**
 * The natives of the props codec.
 */
@CalledFromNative(by = "expo-modules-v2/views/ViewPropsNatives.cpp")
object ViewPropsNatives {
  init {
    ExpoModulesV2.load()
  }

  fun createCodec(decoder: ViewPropsDecoder<*>): Long = nativeCreateCodec(decoder)

  fun destroyCodec(pointer: Long) = nativeDestroyCodec(pointer)

  /**
   * Test-only. Stages the props object [props] holds on top of the props of [baseHandle], as
   * `cloneProps` does, and returns the new handle, or 0 when no prop of the view changed.
   */
  fun stageForTesting(codecPointer: Long, props: JavaScriptValue, baseHandle: Long): Long =
    nativeStageForTesting(codecPointer, nativePointerOf(props), baseHandle, batch = false)

  /**
   * Test-only. As [stageForTesting], with the decoding left to the calling thread's batch when the
   * decoder can decode in batches ([ViewPropsDecoder.supportsBatch]): the handle resolves to nothing
   * until [flushForTesting].
   */
  fun stageBatchedForTesting(codecPointer: Long, props: JavaScriptValue, baseHandle: Long): Long =
    nativeStageForTesting(codecPointer, nativePointerOf(props), baseHandle, batch = true)

  /** Test-only. Decodes the calling thread's batch, as the commit hook does before a commit mounts. */
  fun flushForTesting() = nativeFlushForTesting()

  /**
   * Test-only. Queues [handle] for release, as freeing the Fabric props that own it does. The next
   * [stageForTesting] releases it.
   */
  fun releaseForTesting(handle: Long) = nativeReleaseForTesting(handle)

  @JvmStatic
  private external fun nativeCreateCodec(decoder: Any): Long

  @JvmStatic
  private external fun nativeDestroyCodec(pointer: Long)

  @JvmStatic
  private external fun nativeStageForTesting(codecPointer: Long, valuePointer: Long, baseHandle: Long, batch: Boolean): Long

  @JvmStatic
  private external fun nativeFlushForTesting()

  @JvmStatic
  private external fun nativeReleaseForTesting(handle: Long)
}
