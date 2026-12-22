package io.github.expo.modules.v2.compiler.ir

import beverc.Dynamic
import beverc.callMember
import beverc.get
import beverc.ir.IrTemplates
import beverc.ir.exprRef
import beverc.ir.functionRef
import beverc.model.FunctionTemplate
import beverc.template
import io.github.expo.modules.v2.compiler.ExpoTypeIndexKey
import io.github.expo.modules.v2.compiler.Identifiers
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.ir.util.packageFqName

/**
 * Fills a compilation's index of its shared object, record, union and view props classes, and the lookup of each
 * package that declares any - the objects `ModuleHintGenerator` declares:
 *
 * ```
 * package a                                          // the classes' own package
 * object types$ExpoModulesV2$types_<n>_<hash> : ExpoTypeIndex() {
 *   override fun find(className: String): Any? = when (className) {
 *     "a.Item" -> Item.SharedObjectDefinition$ExpoModulesV2
 *     "a.Point" -> Point.recordCodec$ExpoModulesV2
 *     "a.Shape" -> Shape.unionCodec$ExpoModulesV2
 *     "a.CardProps" -> CardProps.viewPropsDecoder$ExpoModulesV2
 *     else -> null
 *   }
 * }
 *
 * package io.github.expo.modules.v2.hints
 * object types_<n>_<hash> : ExpoTypeIndex() {
 *   override fun find(className: String): Any? = a.types$...find(className) ?: b.types$...find(className)
 * }
 * ```
 *
 * A package's lookup sits in that package because the JVM lets code there name the package's private
 * classes, which Kotlin compiles as package-private - Kotlin's own visibility rules would not let any
 * generated declaration name a private class from another file. The objects hold no state, so loading
 * one runs no user code. A branch reads its description only when it is taken, and every lookup
 * returns `Any?`, so neither creating an index nor verifying it loads a class it names.
 */
internal class ExpoTypeIndexIrTransformer(
  private val context: IrPluginContext,
  private val symbols: SymbolFinder,
) {
  private val irBuiltIns = context.irBuiltIns

  fun transform(moduleFragment: IrModuleFragment) {
    val generated = generatedIndexesOf(moduleFragment)
    val index = generated.firstOrNull { it.isCompilationIndex() } ?: return
    val packageIndexes = generated.filterNot { it.isCompilationIndex() }

    val classesByPackage = moduleFragment.files
      .groupBy { it.packageFqName }
      .mapValues { (_, files) -> files.flatMap(::classesOf) }
    for (packageIndex in packageIndexes) {
      fillPackageIndex(packageIndex, classesByPackage[packageIndex.packageFqName].orEmpty())
    }

    context.fillDefinitionConstructor(index, symbols.constructors.expoTypeIndex, arguments = emptyList())
    val find = index.definitionFunction(Identifiers.Names.FIND)
    find.fillBody(firstFound(find, packageIndexes), context)
  }

  /**
   * `override fun find(className: String): Any? = when (className) { ... else -> null }`, a switch on
   * the hash on the JVM.
   */
  private fun fillPackageIndex(packageIndex: IrClass, classes: List<IrClass>) {
    context.fillDefinitionConstructor(packageIndex, symbols.constructors.expoTypeIndex, arguments = emptyList())
    val find = packageIndex.definitionFunction(Identifiers.Names.FIND)

    val lookup = context.flatWhen(
      irBuiltIns.anyNType,
      classes.mapNotNull { klass ->
        val description = descriptionOf(klass) ?: return@mapNotNull null
        val name = binaryNameOf(klass)
        IrTemplates.expression(template { className: String -> className == name }, find, context) to description
      },
      otherwise = IrSyntheticConstImpl.constNull(irBuiltIns.anyNType),
    )
    val found = exprRef(lookup)
    find.fillBody(template { -> found.get<Any?>() }, context)
  }

  /** The annotated classes declared in [file], nested ones included. Local classes cannot be named from outside. */
  private fun classesOf(file: IrFile): List<IrClass> {
    val found = mutableListOf<IrClass>()
    fun visit(klass: IrClass) {
      found += klass
      klass.declarations.filterIsInstance<IrClass>().forEach(::visit)
    }
    file.declarations.filterIsInstance<IrClass>().forEach(::visit)
    return found
  }

  /**
   * What the index hands back for [klass]: a shared object's definition object, a record's or a
   * union's codec, or a view props class's decoder. Null for any other class, and for one the plugin
   * made nothing for - a shape its checker reports.
   */
  private fun descriptionOf(klass: IrClass): IrExpression? = when {
    klass.hasAnnotation(Identifiers.Classes.ExpoSharedObjectAnnotation) ->
      klass.definitionObject(Identifiers.Names.SHARED_OBJECT_DEFINITION_OBJECT)?.let { objectValue(it.symbol) }

    klass.hasAnnotation(Identifiers.Classes.RecordAnnotation) ->
      readCompanionProperty(klass, Identifiers.Names.CODEC_PROPERTY)

    klass.hasAnnotation(Identifiers.Classes.UnionAnnotation) ->
      readCompanionProperty(klass, Identifiers.Names.UNION_CODEC_PROPERTY)

    klass.hasAnnotation(Identifiers.Classes.ViewPropsAnnotation) ->
      readCompanionProperty(klass, Identifiers.Names.VIEW_PROPS_DECODER_PROPERTY)

    else -> null
  }

  /** `a.types$...find(className) ?: b.types$...find(className) ?: ...`, or `null` with no package index. */
  private fun firstFound(find: IrSimpleFunction, packageIndexes: List<IrClass>): FunctionTemplate {
    val lookups = packageIndexes.map { packageIndex ->
      val index = exprRef(objectValue(packageIndex.symbol))
      val findIn = functionRef(packageIndex.definitionFunction(Identifiers.Names.FIND))
      template { className: String -> index.get<Dynamic>().callMember<Any?>(findIn, className) }
    }
    val last = lookups.lastOrNull() ?: return template { -> null }
    return lookups.dropLast(1).reversed().fold(last) { otherwise, lookup ->
      val first = exprRef(IrTemplates.expression(lookup, find, context))
      val rest = exprRef(IrTemplates.expression(otherwise, find, context))
      template { -> first.get<Any?>() ?: rest.get<Any?>() }
    }
  }

  companion object {
    /** The compilation's index `ModuleHintGenerator` declared in [moduleFragment], or null when there is none. */
    fun typeIndexOf(moduleFragment: IrModuleFragment): IrClass? =
      generatedIndexesOf(moduleFragment).firstOrNull { it.isCompilationIndex() }

    private fun generatedIndexesOf(moduleFragment: IrModuleFragment): List<IrClass> =
      moduleFragment.files
        .flatMap { it.declarations }
        .filterIsInstance<IrClass>()
        .filter { (it.origin as? IrDeclarationOrigin.GeneratedByPlugin)?.pluginKey == ExpoTypeIndexKey }

    /** The compilation's index sits with the hints; each package's lookup, in its package. */
    private fun IrClass.isCompilationIndex(): Boolean = packageFqName == Identifiers.Hints.PACKAGE

    /** The name `Class.getName` gives [klass]: its package, then its classes joined with `$`. */
    fun binaryNameOf(klass: IrClass): String {
      val classId = checkNotNull(klass.classId) { "${klass.kotlinFqName} has no class id" }
      val relative = classId.relativeClassName.asString().replace('.', '$')
      return if (classId.packageFqName.isRoot) relative else "${classId.packageFqName.asString()}.$relative"
    }
  }
}
