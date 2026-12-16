package io.github.expo.modules.v2.compiler.fir

import org.jetbrains.kotlin.diagnostics.KtDiagnosticFactoryToRendererMap
import org.jetbrains.kotlin.diagnostics.KtDiagnosticsContainer

/**
 * The base of every diagnostics object in this plugin.
 *
 * Factories belong to a [KtDiagnosticsContainer], which owns their renderer through
 * `getRendererFactory()`. There is no global renderer registry, so [registerRenderer] has nothing
 * to do.
 */
abstract class ExpoDiagnosticsContainer : KtDiagnosticsContainer() {
  protected fun registerRenderer() = Unit
}

/**
 * The messages of a `BaseDiagnosticRendererFactory`, built on first use. The map's constructor is
 * internal; this factory function is its public replacement.
 */
fun expoRendererMap(
  name: String,
  init: KtDiagnosticFactoryToRendererMap.() -> Unit,
): Lazy<KtDiagnosticFactoryToRendererMap> = KtDiagnosticFactoryToRendererMap(name) { map -> map.init() }
