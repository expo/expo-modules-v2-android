package io.github.expo.modules.v2.react.views

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.modules.v2.react.ExpoModulesV2React
import io.github.expo.modules.v2.views.ViewPropsDecoder
import java.util.concurrent.ConcurrentHashMap

@CalledFromNative(by = "expo-modules-v2-react/views/ExpoViewRegistry.cpp")
object ExpoViewRegistry {
  init {
    ExpoModulesV2React.ensureLoaded()
  }

  /** The native props codec of each registered view type, by name. Codecs live as long as the process. */
  private val codecs = ConcurrentHashMap<String, Long>()

  /**
   * Adds a component descriptor for [name] to React Native's shared provider registry. It joins the
   * component registries already built from it as well, so a view type can be registered before or
   * after the first surface starts. Registering a name again does nothing.
   */
  fun register(
    name: String,
    decoder: ViewPropsDecoder<*>
  ) {
    codecs[name] = nativeRegister(name, decoder)
  }

  /** The native props codec of the view type [name], or 0 when it is not registered. */
  internal fun codecOf(name: String): Long = codecs[name] ?: 0L

  @JvmStatic
  private external fun nativeRegister(name: String, decoder: Any): Long
}
