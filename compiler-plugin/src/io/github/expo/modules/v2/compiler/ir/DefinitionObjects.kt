package io.github.expo.modules.v2.compiler.ir

import beverc.ir.IrTemplates
import beverc.model.FunctionTemplate
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.IrConstructorSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.name.Name

/*
 * Filling the objects the frontend declares with a private constructor and members to fill: the
 * definition objects (`ModuleDefinition$ExpoModulesV2`, `ViewDefinition$ExpoModulesV2`,
 * `SharedObjectDefinition$ExpoModulesV2`) and the type indexes.
 */

/** The definition object [name] the frontend declared in [owner], or null when it declared none. */
internal fun IrClass.definitionObject(name: Name): IrClass? =
  declarations.filterIsInstance<IrClass>().firstOrNull { it.name == name && it.kind == ClassKind.OBJECT }

/** The member [name] the frontend declared in a definition object. */
internal fun IrClass.definitionFunction(name: Name): IrSimpleFunction =
  declarations.filterIsInstance<IrSimpleFunction>().firstOrNull { it.name == name }
    ?: error("The definition object $kotlinFqName has no generated $name")

/**
 * `private constructor() : <superclass>(arguments) { <instance initializers> }`, each argument from a
 * template. beverc's constructor body calls the superclass's constructor without arguments, so a
 * delegating call with any is built here.
 */
internal fun IrPluginContext.fillDefinitionConstructor(
  definition: IrClass,
  superConstructor: IrConstructorSymbol,
  arguments: List<FunctionTemplate>,
  superTypeArguments: List<IrType> = emptyList(),
) {
  val constructor = definition.constructors.single()
  if (arguments.isEmpty() && superTypeArguments.isEmpty()) {
    IrTemplates.constructorBody(constructor, null, this)
    return
  }

  constructor.body = irFactory.createSyntheticBlockBody().apply {
    statements += IrSyntheticDelegatingConstructorCallImpl(
      type = irBuiltIns.unitType,
      symbol = superConstructor,
      typeArgumentsCount = superTypeArguments.size,
    ).apply {
      superTypeArguments.forEachIndexed { index, type -> typeArguments[index] = type }
      val parameters = superConstructor.owner.parameters.filter { it.kind == IrParameterKind.Regular }
      parameters.zip(arguments).forEach { (parameter, argument) ->
        this.arguments[parameter.indexInParameters] = IrTemplates.expression(argument, constructor, this@fillDefinitionConstructor)
      }
    }
    statements += IrSyntheticInstanceInitializerCallImpl(definition.symbol, irBuiltIns.unitType)
  }
}
