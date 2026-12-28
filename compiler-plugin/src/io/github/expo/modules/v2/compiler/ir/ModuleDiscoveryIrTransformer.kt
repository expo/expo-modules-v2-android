package io.github.expo.modules.v2.compiler.ir

import beverc.Dynamic
import beverc.call
import beverc.get
import beverc.ir.IrTemplates
import beverc.ir.constructorRef
import beverc.ir.exprListRef
import beverc.ir.exprRef
import beverc.ir.functionRef
import beverc.ir.typeRef
import beverc.model.FunctionTemplate
import beverc.spread
import beverc.template
import beverc.typeArgs
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.ModuleDiscoveryOrigin
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.starProjectedType
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getPackageFragment
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.util.isObject
import org.jetbrains.kotlin.ir.util.isSubclassOf
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import java.io.File

/**
 * Replaces every `discoveredExpoPackages()` call with the definitions of the modules the hints on the
 * classpath name, and of this compilation's own, grouped by package:
 *
 * ```
 * mapOf<String, ExpoPackage>(Pair("expo-font", ExpoPackage(listOf(First.ModuleDefinition$ExpoModulesV2, ...))), ...)
 * ```
 *
 * every `discoveredExpoTypes()` call with an index of the shared object, record and union classes, found
 * the same way, and every `moduleDefinitionOf<T>()` call with `T.ModuleDefinition$ExpoModulesV2`.
 * Every module must have a package, so the map has them all; one without is a compile error.
 */
internal class ModuleDiscoveryIrTransformer(
  private val context: IrPluginContext,
  private val symbols: SymbolFinder,
  private val scanner: ModuleHintScanner,
  private val moduleFragment: IrModuleFragment,
  private val ownPackage: String?,
  private val messages: MessageCollector,
) : IrElementTransformerVoidWithContext() {

  private enum class Kind {
    /** An `@ExpoModule` class, named by its hint. */
    MODULE,

    /** A compilation's index of its shared object, record and union classes - an `ExpoTypeIndex` object. */
    TYPE_INDEX,
  }

  /** A module, or a compilation's type index, found on the classpath or in this compilation. */
  private class Discovered(
    val declaration: IrClassSymbol,
    val kind: Kind,
    val packageName: String?,
    val root: File? = null,
  )

  private class DiscoveredPackage(
    val name: String,
    val modules: List<IrClassSymbol>,
  )

  private val discovered: List<Discovered> by lazy {
    classpathDeclarations() + localDeclarations()
  }

  /** The type indexes of the compilations on the classpath and of this one. */
  private val typeIndexes: List<IrClassSymbol> by lazy {
    discovered.filter { it.kind == Kind.TYPE_INDEX }.map { it.declaration }.sortedDistinct()
  }

  private val packages: List<DiscoveredPackage> by lazy {
    reportPackageProblems()
    discovered
      .filter { it.kind == Kind.MODULE && it.packageName != null }
      // A module without a package was reported as an error above; leave it out.
      .groupBy { it.packageName!! }
      .map { (name, found) -> DiscoveredPackage(name, found.map { it.declaration }.sortedDistinct()) }
      .sortedBy { it.name }
  }

  /** `listOf(vararg elements: T)` */
  private val listOf: IrSimpleFunctionSymbol by lazy { varargFunction(Identifiers.Callables.listOf) }

  /** `mapOf(vararg pairs: Pair<K, V>)` */
  private val mapOf: IrSimpleFunctionSymbol by lazy { varargFunction(Identifiers.Callables.mapOf) }

  /** `ModuleDefinition<*>` */
  private val definitionType: IrType by lazy { symbols.classes.moduleDefinition.starProjectedType }

  override fun visitCall(expression: IrCall): IrExpression {
    val call = super.visitCall(expression)
    val function = expression.symbol.owner
    return when {
      function.isIntrinsic(Identifiers.Callables.discoveredExpoPackages) -> packageMap()
      function.isIntrinsic(Identifiers.Callables.discoveredExpoTypes) -> combinedTypeIndex(typeIndexes)
      // The no-argument overloads only: `codecFor(clazz)` and `viewPropsDecoderFor(clazz)` are lookups.
      function.isIntrinsic(Identifiers.Callables.codecFor) && function.hasNoValueParameters() -> codecOf(expression)
      function.isIntrinsic(Identifiers.Callables.viewPropsDecoderFor) && function.hasNoValueParameters() ->
        viewPropsDecoderOf(expression)
      function.isIntrinsic(Identifiers.Callables.moduleDefinitionOf) -> definitionOf(expression)
      else -> call
    }
  }

  private fun IrSimpleFunction.isIntrinsic(callable: CallableId): Boolean =
    name == callable.callableName &&
      parentClassOrNull == null &&
      getPackageFragment().packageFqName == callable.packageName

  /** `listOf<ModuleDefinition<*>>(First.ModuleDefinition$ExpoModulesV2, ...)` */
  private fun moduleList(modules: List<IrClassSymbol>): IrExpression =
    listOf(definitionType, modules.map { definitionOf(it.owner) })

  /**
   * `CombinedExpoTypeIndex(listOf(types_a, types_b, ...))`: each compilation's own index, which looks a
   * class up only when asked. Building it loads those objects alone, none of the classes they name.
   */
  private fun combinedTypeIndex(indexes: List<IrClassSymbol>): IrExpression {
    val list = exprRef(listOf(symbols.classes.expoTypeIndex.owner.defaultType, indexes.map(::objectValue)))
    val newIndex = constructorRef(symbols.constructors.combinedExpoTypeIndex.owner)
    return expression(template { -> newIndex.call<Dynamic>(list.get<Dynamic>()) })
  }

  /** `listOf<E>(elements...)`, with the origin the dumps look for. */
  private fun listOf(elementType: IrType, elements: List<IrExpression>): IrExpression {
    val listOf = functionRef(listOf.owner)
    val element = typeRef(elementType)
    val all = exprListRef(elements)
    return expression(template { -> listOf.call<Dynamic>(typeArgs(element), *all.spread<Any?>()) }, ModuleDiscoveryOrigin)
  }

  /** `P.viewPropsDecoder$ExpoModulesV2` for `viewPropsDecoderFor<P>()`; the frontend made sure `P` is a `@ViewProps` class. */
  private fun viewPropsDecoderOf(call: IrCall): IrExpression {
    val props = call.typeArguments.single()?.classOrNull?.owner
      ?: error("viewPropsDecoderFor() needs a @ViewProps class as its type argument - the frontend should have caught this")
    return readCompanionProperty(props, Identifiers.Names.VIEW_PROPS_DECODER_PROPERTY)
      ?: error("${props.kotlinFqName} has no generated ViewPropsDecoder - was it compiled with the Expo Modules v2 plugin?")
  }

  private fun IrSimpleFunction.hasNoValueParameters(): Boolean = parameters.none { it.kind == IrParameterKind.Regular }

  /** `T.recordCodec$ExpoModulesV2` for `codecFor<T>()`; the frontend made sure `T` is a record. */
  private fun codecOf(call: IrCall): IrExpression {
    val record = call.typeArguments.single()?.classOrNull?.owner
      ?: error("codecFor() needs a record class as its type argument - the frontend should have caught this")
    return readCompanionProperty(record, Identifiers.Names.CODEC_PROPERTY)
      ?: error("${record.kotlinFqName} has no generated RecordCodec - was it compiled with the Expo Modules v2 plugin?")
  }

  /** `T.ModuleDefinition$ExpoModulesV2` for `moduleDefinitionOf<T>()`; the frontend made sure `T` is a module. */
  private fun definitionOf(call: IrCall): IrExpression {
    val module = call.typeArguments.singleOrNull()?.classOrNull?.owner
      ?: error("moduleDefinitionOf() needs a module class as its type argument - the frontend should have caught this")
    return definitionOf(module)
  }

  private fun definitionOf(module: IrClass): IrExpression =
    objectValue(symbols.definitionObject(module, Identifiers.Names.MODULE_DEFINITION_OBJECT))

  /** `mapOf<String, ExpoPackage>(Pair("expo-font", ExpoPackage(listOf(...))), ...)` */
  private fun packageMap(): IrExpression {
    val newPair = constructorRef(symbols.constructors.pair.owner)
    val newPackage = constructorRef(symbols.constructors.expoPackage.owner)
    val pairs = exprListRef(
      packages.map { found ->
        val name = found.name
        val modules = exprRef(moduleList(found.modules))
        expression(template { -> newPair.call<Dynamic>(name, newPackage.call<Dynamic>(modules.get<Dynamic>())) })
      },
    )
    val mapOf = functionRef(mapOf.owner)
    val key = typeRef(context.irBuiltIns.stringType)
    val value = typeRef(symbols.classes.expoPackage.owner.defaultType)
    return expression(
      template { -> mapOf.call<Dynamic>(typeArgs(key, value), *pairs.spread<Any?>()) },
      ModuleDiscoveryOrigin,
    )
  }

  private fun expression(template: FunctionTemplate, origin: IrStatementOrigin? = null): IrExpression {
    val scope = currentDeclarationParent ?: error("A discovery call outside any declaration")
    return IrTemplates.expression(template, scope, context, origin)
  }

  /**
   * Reports every module without a package as an error: `discoveredExpoPackages()` is the only list of
   * modules, so one left out of every package would never be registered.
   */
  private fun reportPackageProblems() {
    val unmapped = discovered
      .filter { it.kind == Kind.MODULE && it.packageName == null }
      .sortedBy { it.declaration.owner.kotlinFqName.asString() }
    if (unmapped.isEmpty()) {
      return
    }
    val listed = unmapped.joinToString(separator = "\n") { found ->
      val from = found.root?.let { "from $it" } ?: "declared by this compilation"
      "  ${found.declaration.owner.kotlinFqName} ($from)"
    }
    messages.report(
      CompilerMessageSeverity.ERROR,
      "Expo Modules v2: discoveredExpoPackages() cannot place ${unmapped.size} module(s) in a package, " +
        "because the compilation that declares each was given no package name. Set " +
        "`expoModulesV2.packageName` for that project - the library's, or this one for its own " +
        "modules - or pass the compiler plugin's `packageName` option to its compilation:\n$listed",
    )
  }

  private fun varargFunction(callable: CallableId): IrSimpleFunctionSymbol =
    context
      .referenceFunctions(callable)
      .single { candidate ->
        val regular = candidate.owner.parameters.filter { it.kind == IrParameterKind.Regular }
        regular.size == 1 && regular[0].varargElementType != null
      }

  private fun List<IrClassSymbol>.sortedDistinct(): List<IrClassSymbol> =
    distinct().sortedBy { it.owner.kotlinFqName.asString() }

  private fun classpathDeclarations(): List<Discovered> = scanner.hints.map { hint ->
    val hintClass = context.referenceClass(hint)
      ?: error(
        "Expo Modules v2: the compile classpath holds a module hint, ${hint.asSingleFqName()}, " +
          "that the compiler cannot resolve. The library it came from is probably only partly on " +
          "the classpath; make sure the dependency that compiled the module is declared as a " +
          "compile dependency (api/implementation), not runtimeOnly.",
      )
    if (hintClass.owner.isObject && hintClass.owner.isSubclassOf(symbols.classes.expoTypeIndex.owner)) {
      return@map Discovered(hintClass, Kind.TYPE_INDEX, packageName = null, scanner.rootOf(hint))
    }
    val packageName = hintClass.owner.functions.firstNotNullOfOrNull { Identifiers.Hints.packageNameOf(it.name) }
    val member = hintClass.owner.functions.firstOrNull { it.name == Identifiers.Hints.MEMBER }
    val declaration = member?.returnType?.classOrNull
      ?: error(
        "Expo Modules v2: ${hint.asSingleFqName()} is not a module hint this compiler plugin " +
          "understands - it has no `${Identifiers.Hints.MEMBER}()` member naming a module, and is no " +
          "type index either. It was " +
          "compiled by a different version of the plugin; align the plugin version across the " +
          "modules of this build.",
      )
    Discovered(declaration, Kind.MODULE, packageName, scanner.rootOf(hint))
  }

  private fun localDeclarations(): List<Discovered> {
    val found = mutableListOf<Discovered>()
    val localVisitor = object : IrVisitorVoid() {
      override fun visitElement(element: IrElement) {
        element.acceptChildrenVoid(this)
      }

      override fun visitClass(declaration: IrClass) {
        if (declaration.hasAnnotation(Identifiers.FqNames.EXPO_MODULE_ANNOTATION)) {
          found += Discovered(declaration.symbol, Kind.MODULE, packageName = ownPackage)
        }
        declaration.acceptChildrenVoid(this)
      }
    }
    moduleFragment.acceptChildrenVoid(localVisitor)
    ExpoTypeIndexIrTransformer.typeIndexOf(moduleFragment)?.let {
      found += Discovered(it.symbol, Kind.TYPE_INDEX, packageName = null)
    }
    return found
  }
}
