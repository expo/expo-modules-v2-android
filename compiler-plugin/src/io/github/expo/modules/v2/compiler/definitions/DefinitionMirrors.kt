package io.github.expo.modules.v2.compiler.definitions

import beverc.Mirror

/*
 * The runtime's definition classes, as the shapes of the definition objects see them (see
 * records/RecordMirrors.kt). Abstract classes, as the runtime's are: a shape overrides their members.
 */

@Mirror("io.github.expo.modules.v2.modules.ModuleDefinition")
abstract class ModuleDefinitionMirror<M> {
  abstract fun createModule(): M

  open fun views(): List<ViewDefinitionMirror> = emptyList()

  abstract fun define(builder: ModuleBuilderMirror)
}

@Mirror("io.github.expo.modules.v2.views.ViewDefinition")
abstract class ViewDefinitionMirror {
  abstract fun createView(context: Any): Any
}

@Mirror("io.github.expo.modules.v2.sharedobjects.SharedObjectDefinition")
abstract class SharedObjectDefinitionMirror {
  abstract fun define(builder: ModuleBuilderMirror)
}

@Mirror("io.github.expo.modules.v2.modules.ModuleBuilder")
interface ModuleBuilderMirror
