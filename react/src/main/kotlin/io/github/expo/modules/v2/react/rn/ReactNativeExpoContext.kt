package io.github.expo.modules.v2.react.rn

import com.facebook.react.bridge.ReactApplicationContext
import io.github.expo.modules.v2.ExpoObject
import io.github.expo.modules.v2.module
import io.github.expo.modules.v2.react.ReactExpoContext
import io.github.expo.modules.v2.react.ReactRuntime

/**
 * The context of an app whose React Native modules Expo Modules v2 serves (see
 * [io.github.expo.modules.v2.react.ExpoBindingsInstaller]): the [ReactExpoContext] plus what the
 * modules standing in for React Native's own need - the runtime, to call back into JavaScript the way
 * React Native's callbacks do, and a way to emit `RCTDeviceEventEmitter` events.
 *
 * Registers [DeviceEventEmitterModule], which carries those events.
 */
open class ReactNativeExpoContext(reactContext: ReactApplicationContext) : ReactExpoContext(reactContext) {
  init {
    moduleRegistry.register(DeviceEventEmitterModule())
  }

  @Volatile
  private var attached: ReactRuntime? = null

  /** The runtime the modules serve. Set once, by [attach]. */
  val runtime: ReactRuntime
    get() = attached ?: error("No runtime is attached to this context yet")

  fun attach(runtime: ReactRuntime) {
    check(attached == null) { "A runtime is already attached to this context" }
    attached = runtime
  }

  /**
   * Runs [job] on the JS thread later, never inline - the way React Native calls a module's
   * `Callback`. A JavaScript function handed to a module is then called on the thread it lives on,
   * without blocking the calling thread for it.
   */
  fun runOnJS(job: () -> Unit) {
    attached?.asyncContext?.scheduler?.post(job)
  }

  /**
   * Emits [name] with [payload] through React Native's `RCTDeviceEventEmitter`, where the JavaScript
   * of React Native listens for native events. [payload] is converted as an `Any?`: null, a
   * boolean, number or string, or lists and string-keyed maps of those.
   */
  fun emitDeviceEvent(name: String, payload: Any?) {
    module<DeviceEventEmitterModule>()?.onDeviceEvent?.emit(DeviceEvent(name, payload))
  }
}

/** The [ReactNativeExpoContext] this module or shared object belongs to. */
val ExpoObject.rnContext: ReactNativeExpoContext
  get() = context as ReactNativeExpoContext
