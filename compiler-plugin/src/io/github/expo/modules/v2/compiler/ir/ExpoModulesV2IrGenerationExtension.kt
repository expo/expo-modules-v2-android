package io.github.expo.modules.v2.compiler.ir

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid

class ExpoModulesV2IrGenerationExtension(
  private val services: IrServicesProvider,
  private val hints: ModuleHintScanner,
  private val packageName: String? = null,
  private val messages: MessageCollector = MessageCollector.NONE,
) : IrGenerationExtension {
  override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
    val services = services.get(pluginContext, moduleFragment)
    val symbols = services.symbols
    val poet = services.poet

    val visitors = listOf(
      ViewPropsIrTransformer(pluginContext, symbols, poet),
      ExpoViewIrTransformer(pluginContext, symbols),
      ExpoModuleIrTransformer(symbols, pluginContext, poet),
      ExpoSharedObjectIrTransformer(pluginContext, symbols, poet)
    )
    visitors.forEach(moduleFragment::acceptChildrenVoid)
    // After the codecs and definitions exist, which the index hands out.
    ExpoTypeIndexIrTransformer(pluginContext, symbols).transform(moduleFragment)

    val transformers = listOf(
      PropsDiffIrTransformer(pluginContext),
      ModuleDiscoveryIrTransformer(
        context = pluginContext,
        symbols = symbols,
        scanner = hints,
        moduleFragment = moduleFragment,
        ownPackage = packageName,
        messages = messages
      )
    )
    transformers.forEach(moduleFragment::transformChildrenVoid)
  }
}
