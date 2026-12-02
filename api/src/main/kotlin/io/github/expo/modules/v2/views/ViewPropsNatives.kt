package io.github.expo.modules.v2.views

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.nativePointerOf
import io.github.expo.modules.v2.core.ExpoModulesV2
import io.github.expo.modules.v2.jsi.JavaScriptValue

/**
 * PROTOTYPE. The natives of the props codec.
 *
 * In an app the component descriptor owns the codec, and Kotlin calls none of these. They let a
 * desktop test run the same native codec on props objects from a Hermes runtime, without React Native.
 */
@CalledFromNative(by = "expo-modules-v2/views/ViewPropsNatives.cpp")
object ViewPropsNatives {
  init {
    ExpoModulesV2.load()
  }

  /** Creates the native codec for [decoder] and returns its address. Free it with [destroyCodec]. */
  fun createCodec(decoder: ViewPropsDecoder<*>): Long = nativeCreateCodec(decoder)

  fun destroyCodec(pointer: Long) = nativeDestroyCodec(pointer)

  /**
   * Test-only. Stages the props object [props] holds on top of the props of [baseHandle], as
   * `cloneProps` does, and returns the new handle, or 0 when no prop of the view changed.
   */
  fun stageForTesting(codecPointer: Long, props: JavaScriptValue, baseHandle: Long): Long =
    nativeStageForTesting(codecPointer, nativePointerOf(props), baseHandle)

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
  private external fun nativeStageForTesting(codecPointer: Long, valuePointer: Long, baseHandle: Long): Long

  @JvmStatic
  private external fun nativeReleaseForTesting(handle: Long)
}
