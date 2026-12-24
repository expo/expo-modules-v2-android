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
   * Stages the props [names] and [values] (as `ReadableMap.toHashMap()` gives them: null, `Boolean`,
   * `Double`, `String`, `List`, `Map`) on top of the props of [baseHandle], with no JavaScript
   * runtime, on any thread. Returns the new handle, which the caller owns, or 0 when no prop of the
   * view changed or staging failed. A prop that fails fails alone and is logged.
   */
  fun stageValues(codecPointer: Long, names: Array<Any?>, values: Array<Any?>, baseHandle: Long): Long =
    nativeStageValues(codecPointer, names, values, baseHandle)

  /**
   * Test-only. Stages the props object [props] holds on top of the props of [baseHandle], as
   * `cloneProps` does, and returns the new handle, or 0 when no prop of the view changed.
   */
  fun stageForTesting(codecPointer: Long, props: JavaScriptValue, baseHandle: Long): Long =
    nativeStageForTesting(codecPointer, nativePointerOf(props), baseHandle)

  /**
   * Test-only. As [stageForTesting], for props that have no JavaScript runtime behind them, as
   * `RawProps` built from `folly::dynamic` do (Reanimated, `setNativeProps`, animations): the object
   * is copied into plain data, and staged from that.
   */
  fun stageTreeForTesting(codecPointer: Long, props: JavaScriptValue, baseHandle: Long): Long =
    nativeStageTreeForTesting(codecPointer, nativePointerOf(props), baseHandle)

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
  private external fun nativeStageValues(
    codecPointer: Long,
    names: Array<Any?>,
    values: Array<Any?>,
    baseHandle: Long
  ): Long

  @JvmStatic
  private external fun nativeStageForTesting(codecPointer: Long, valuePointer: Long, baseHandle: Long): Long

  @JvmStatic
  private external fun nativeStageTreeForTesting(codecPointer: Long, valuePointer: Long, baseHandle: Long): Long

  @JvmStatic
  private external fun nativeReleaseForTesting(handle: Long)
}
