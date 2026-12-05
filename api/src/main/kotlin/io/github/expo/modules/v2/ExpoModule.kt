package io.github.expo.modules.v2

import kotlin.reflect.KClass

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class ExpoModule(
  val name: String = "",
  val classes: Array<KClass<*>> = [],
  /**
   * The [@ExpoView][ExpoView] classes of the module that are declared outside it. An `@ExpoView` class
   * nested in the module is one of its views without being listed. JavaScript reads each view from the
   * module object as a React component, under the view's name.
   *
   * The views listed here come first, then the nested ones in declaration order; the first view is
   * also the module's default view.
   */
  val views: Array<KClass<*>> = [],
)
