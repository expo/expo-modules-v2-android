package io.github.expo.modules.v2.react.rn

import io.github.expo.modules.v2.Event
import io.github.expo.modules.v2.ExpoModule
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.Record

@Record
data class DeviceEvent(val name: String, val payload: Any?) : io.github.expo.modules.v2.records.Record

/**
 * Carries native events to React Native's `RCTDeviceEventEmitter` as Expo Modules v2 events.
 * [io.github.expo.modules.v2.react.ExpoBindingsInstaller] subscribes to [onDeviceEvent] before the
 * bundle runs, with a listener that hands each event to `globalThis.__rctDeviceEventEmitter.emit`.
 * Emit through [ReactNativeExpoContext.emitDeviceEvent].
 */
@ExpoModule(name = "ExpoRNDeviceEventEmitter")
class DeviceEventEmitterModule : Module() {
  @Event(name = "deviceEvent")
  val onDeviceEvent = event<DeviceEvent>()

  companion object {
    /** MUST match `kDeviceEventEmitterModule` in `ExpoBindingsInstaller.cpp`. */
    const val NAME = "ExpoRNDeviceEventEmitter"
  }
}
