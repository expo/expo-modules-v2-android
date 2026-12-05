package io.github.expo.modules.v2

import io.github.expo.modules.v2.modules.ModuleBuilder
import io.github.expo.modules.v2.views.ViewType

abstract class Module : ExpoObject() {
  open fun `define$ExpoModulesV2`(builder: ModuleBuilder): String? = null

  open fun `name$ExpoModulesV2`(): String? = null

  /**
   * The views of `@ExpoModule(views = [...])`, which the compiler plugin lists here. Read without
   * defining the module: React Native has to know every view before the first surface starts.
   */
  open fun `views$ExpoModulesV2`(): List<ViewType> = emptyList()

  open fun onDestroy() = Unit
}
