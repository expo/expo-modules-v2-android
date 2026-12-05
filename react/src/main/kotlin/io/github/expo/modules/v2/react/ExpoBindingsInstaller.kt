package io.github.expo.modules.v2.react

import com.facebook.jni.HybridData
import com.facebook.proguard.annotations.DoNotStrip
import com.facebook.react.runtime.BindingsInstaller
import io.github.expo.kolibri.CalledFromNative

/**
 * Hands Expo Modules v2 the `jsi::Runtime` of a bridgeless React Native host before its bundle runs.
 * Pass it as the `bindingsInstaller` of the host's `ReactHostDelegate` (`getDefaultReactHost` takes
 * one).
 *
 * On the JS thread, once the runtime exists and before the bundle is evaluated, React Native runs the
 * native install function, which calls [install] with the runtime's address: attach a [ReactRuntime]
 * there with [ReactRuntime.attach]. Modules are then in `expo.modules` before any JavaScript of the
 * app runs.
 *
 * With [serveReactNativeModules] (experimental), it then also installs `global.__turboModuleProxy`,
 * which React Native's `TurboModuleRegistry` asks first: it answers with `expo.modules[name]`, so
 * every module React Native's JavaScript asks for by name is served by the Expo module registered
 * under that name, and other names fall through to React Native's own modules. Attach with a
 * [io.github.expo.modules.v2.react.rn.ReactNativeExpoContext] for its modules: the events it emits
 * with `emitDeviceEvent` reach React Native's `RCTDeviceEventEmitter`.
 */
@DoNotStrip
@CalledFromNative(by = "expo-modules-v2-react/ExpoBindingsInstaller.h")
class ExpoBindingsInstaller(
  private val install: (runtimePointer: Long) -> Unit,
  serveReactNativeModules: Boolean = false,
) : BindingsInstaller(initHybrid()) {
  init {
    nativeBind(serveReactNativeModules)
  }

  @DoNotStrip
  @Suppress("unused") // From native, on the JS thread.
  private fun onInstall(runtimePointer: Long) = install(runtimePointer)

  private external fun nativeBind(serveReactNativeModules: Boolean)

  private companion object {
    init {
      ExpoModulesV2React.ensureLoaded()
    }

    @JvmStatic
    external fun initHybrid(): HybridData
  }
}
