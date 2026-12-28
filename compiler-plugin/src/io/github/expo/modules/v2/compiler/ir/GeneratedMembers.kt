package io.github.expo.modules.v2.compiler.ir

import beverc.ir.IrTemplates
import beverc.model.FunctionTemplate
import beverc.plugin.dsl.context.IrClassContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.file
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.name.Name

/*
 * Finding the members the frontend declared from a shape, to fill their bodies in IR.
 */

/** The function [name] declared in this class. */
internal fun IrClass.declaredFunction(name: Name): IrSimpleFunction =
  declarations.filterIsInstance<IrSimpleFunction>().firstOrNull { it.name == name }
    ?: error("$kotlinFqName declares no $name")

/** The backing field of the property [name] declared in this class. */
internal fun IrClass.declaredBackingField(name: Name): IrField =
  declarations.filterIsInstance<IrProperty>().firstOrNull { it.name == name }?.backingField
    ?: error("$kotlinFqName declares no property $name with a backing field")

/**
 * Fills the body of this function, declared in FIR from a shape or in IR, with [template]. Unlike
 * [IrTemplates.generateBody], a template that does not fit is a bug of the plugin, so it throws.
 */
internal fun IrSimpleFunction.fillBody(template: FunctionTemplate, context: IrPluginContext) {
  IrTemplates.generateBody(this, template.instantiate(name.asString()), context)
}

internal fun IrSimpleFunction.dispatchReceiver(): IrValueParameter =
  parameters.single { it.kind == IrParameterKind.DispatchReceiver }

/**
 * One [T] per compilation, made from that compilation's [IrServices]: the state of a feature's bodies,
 * such as the descriptor fields it has added so far.
 */
internal class PerCompilation<T : Any>(
  private val services: IrServicesProvider,
  private val create: (IrServices) -> T,
) {
  private var current: Pair<IrServices, T>? = null

  operator fun get(context: IrClassContext): T =
    get(services.get(context.pluginContext, context.owner.file.module))

  operator fun get(services: IrServices): T {
    current?.takeIf { it.first === services }?.let { return it.second }
    return create(services).also { current = services to it }
  }
}

/**
 * `when { conditions[0] -> results[0]; ...; else -> otherwise }`: one flat `when`, of [type].
 *
 * A template's `when` has a fixed number of branches, so a `when` over a class's props or variants is
 * built here, its conditions and results from templates. Flat rather than an `if` chain: the JVM
 * backend turns a flat `when` over constants into a switch, and it nests no deeper with more branches.
 */
internal fun IrPluginContext.flatWhen(
  type: IrType,
  branches: List<Pair<IrExpression, IrExpression>>,
  otherwise: IrExpression? = null,
): IrExpression = IrSyntheticWhenImpl(type).apply {
  for ((condition, result) in branches) {
    this.branches += IrSyntheticBranchImpl(condition, result)
  }
  if (otherwise != null) {
    this.branches += IrSyntheticElseBranchImpl(IrSyntheticConstImpl.boolean(irBuiltIns.booleanType, true), otherwise)
  }
}
