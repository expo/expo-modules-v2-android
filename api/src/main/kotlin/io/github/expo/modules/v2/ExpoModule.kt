package io.github.expo.modules.v2

import kotlin.reflect.KClass

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class ExpoModule(
  val name: String = "",
  val classes: Array<KClass<*>> = [],
  /**
   * The [@ExpoView][ExpoView] classes of the module. JavaScript reads each one from the module object
   * as a React component, under the view's name. The first one is also the module's default view.
   */
  val views: Array<KClass<*>> = [],
)
