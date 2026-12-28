package io.github.expo.modules.v2.compiler.ir

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment

/** The plugin's IR helpers for one compilation. */
class IrServices(
  val context: IrPluginContext,
  moduleFragment: IrModuleFragment,
) {
  val symbols = SymbolFinder(context)
  val poet = TypeDescriptorPoet(context, symbols, moduleFragment)
}

/**
 * Hands out one [IrServices] per compilation, to the plugin's own IR passes and to the bodies its
 * beverc features generate. Those run in beverc's IR extension, which only passes them the
 * [IrPluginContext], so whichever asks first creates the services and the other reuses them.
 */
class IrServicesProvider {
  private var current: IrServices? = null

  fun get(context: IrPluginContext, moduleFragment: IrModuleFragment): IrServices {
    current?.takeIf { it.context === context }?.let { return it }
    return IrServices(context, moduleFragment).also { current = it }
  }
}
