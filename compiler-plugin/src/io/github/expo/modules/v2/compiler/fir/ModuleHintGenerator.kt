package io.github.expo.modules.v2.compiler.fir

import beverc.Mirror
import beverc.Shape
import beverc.fir.bind
import beverc.fir.createConstructorsFromShape
import beverc.fir.createFunctionFromShape
import beverc.fir.createFunctionsFromShape
import beverc.fir.createTopLevelClassFromShape
import beverc.shape
import io.github.expo.modules.v2.compiler.ExpoTypeIndexKey
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.ModuleHintKey
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirDeclarationOrigin
import org.jetbrains.kotlin.fir.extensions.ExperimentalTopLevelDeclarationsGenerationApi
import org.jetbrains.kotlin.fir.extensions.FirDeclarationGenerationExtension
import org.jetbrains.kotlin.fir.extensions.MemberGenerationContext
import org.jetbrains.kotlin.fir.extensions.predicateBasedProvider
import org.jetbrains.kotlin.fir.symbols.impl.FirClassLikeSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.constructType
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames

/**
 * Leaves a hint for every `@ExpoModule` this compilation declares, and one index of its
 * `@ExpoSharedObject`, `@Record`, `@Union` and `@ViewProps` classes:
 *
 * ```
 * package io.github.expo.modules.v2.hints
 *
 * interface expo_modules_v2demo_ExpoV2Demo_<hash> {     generated, : nothing
 *   fun module(): expo.modules.v2demo.ExpoV2Demo          abstract - the return type is the payload
 *   fun package_expo_2dfont()                             only with a [packageName] - the name is the payload
 * }
 *
 * object types_<hash> : ExpoTypeIndex() {               one per compilation that declares any
 *   override fun find(className: String): Any?            filled in IR: asks each package's lookup
 * }
 *
 * package expo.modules.v2demo                            and in each package that declares any:
 * object types$ExpoModulesV2$<hash> : ExpoTypeIndex() {
 *   override fun find(className: String): Any?            filled in IR: a `when` over the package's classes
 * }
 * ```
 *
 * The declarations come from the shapes at the bottom of this file. The members are generated here rather than in IR, so they are in the declarations' Kotlin metadata
 * and a compilation that loads them from its classpath sees them. Each package's lookup sits in that
 * package so the JVM lets it name the package's private classes; see `ExpoTypeIndexIrTransformer`.
 */
@OptIn(ExperimentalTopLevelDeclarationsGenerationApi::class)
class ModuleHintGenerator(
  session: FirSession,
  packageName: String? = null,
) : FirDeclarationGenerationExtension(session) {
  private val packageMember: Name? = packageName?.let(Identifiers.Hints::packageMemberFor)

  /** Each module hint, with the module it names. */
  private val hints: Map<ClassId, FirRegularClassSymbol> by lazy {
    session.predicateBasedProvider
      .getSymbolsByPredicate(session.expoModulePredicates.predicate)
      .filterIsInstance<FirRegularClassSymbol>()
      .associateBy { Identifiers.Hints.classIdFor(it.classId) }
  }

  /** This compilation's shared object, record, union and view props classes. */
  private val indexedClasses: List<ClassId> by lazy {
    listOf(
      session.sharedObjectPredicates.lookupPredicate,
      session.recordPredicates.lookupPredicate,
      session.unionPredicates.lookupPredicate,
      session.viewPropsPredicates.lookupPredicate,
    ).asSequence()
      .flatMap { session.predicateBasedProvider.getSymbolsByPredicate(it) }
      .filterIsInstance<FirRegularClassSymbol>()
      .map { it.classId }
      .distinct()
      .sortedBy { it.asString() }.toList()
  }

  /**
   * The index of this compilation's classes, or null when it has none. Its name comes from the
   * classes it indexes, which no other compilation declares.
   */
  private val typeIndex: ClassId? by lazy {
    indexedClasses.takeIf { it.isNotEmpty() }?.let { classes ->
      Identifiers.Hints.typeIndexClassIdFor(classes.map { it.asString() })
    }
  }

  /** The lookup of each package that declares any of the classes, named after the compilation's index. */
  private val packageIndexes: Set<ClassId> by lazy {
    val index = typeIndex ?: return@lazy emptySet()
    indexedClasses
      .map { it.packageFqName }
      .toSet()
      .map { ClassId(it, Name.identifier(Identifiers.Literals.PACKAGE_TYPE_INDEX_PREFIX + index.shortClassName.asString())) }
      .toSet()
  }

  /*
   * Only the hints package needs announcing: a package's lookup sits in a package its classes already
   * make exist. This is also asked before the annotated classes can be listed, so it must not list them.
   */
  override fun hasPackage(packageFqName: FqName): Boolean =
    packageFqName == Identifiers.Hints.PACKAGE

  override fun getTopLevelClassIds(): Set<ClassId> = hints.keys + setOfNotNull(typeIndex) + packageIndexes

  override fun generateTopLevelClassLikeDeclaration(classId: ClassId): FirClassLikeSymbol<*>? = when (classId) {
    typeIndex, in packageIndexes -> createTopLevelClassFromShape(classId, typeIndexShape.bind(), ExpoTypeIndexKey).symbol
    in hints -> hints[classId]?.let { createTopLevelClassFromShape(classId, hintShapeOf(it), ModuleHintKey).symbol }
    else -> null
  }

  override fun generateConstructors(context: MemberGenerationContext): List<FirConstructorSymbol> {
    val owner = context.owner
    if (!owner.isTypeIndex()) {
      return emptyList()
    }
    // The backend writes the body.
    return createConstructorsFromShape(owner, typeIndexShape.bind(), ExpoTypeIndexKey).map { it.symbol }
  }

  override fun getCallableNamesForClass(
    classSymbol: FirClassSymbol<*>,
    context: MemberGenerationContext,
  ): Set<Name> = when {
    classSymbol.isHint() -> setOfNotNull(Identifiers.Hints.MEMBER, packageMember)
    classSymbol.isTypeIndex() -> setOf(SpecialNames.INIT, Identifiers.Names.FIND)
    else -> emptySet()
  }

  override fun generateFunctions(
    callableId: CallableId,
    context: MemberGenerationContext?,
  ): List<FirNamedFunctionSymbol> {
    val owner = context?.owner ?: return emptyList()
    val name = callableId.callableName

    if (owner.isTypeIndex()) {
      return createFunctionsFromShape(owner, typeIndexShape.bind(), name, ExpoTypeIndexKey).map { it.symbol }
    }

    if (!owner.isHint()) {
      return emptyList()
    }
    val module = hints[owner.classId] ?: return emptyList()
    val shape = hintShapeOf(module)
    return when (name) {
      // One shape function under the name that carries the package's.
      packageMember -> listOf(createFunctionFromShape(owner, shape, PACKAGE_MEMBER, ModuleHintKey, name = name).symbol)
      Identifiers.Hints.MEMBER -> createFunctionsFromShape(owner, shape, name, ModuleHintKey).map { it.symbol }
      else -> emptyList()
    }
  }

  /** The hint's shape, its `module()` returning [module]. */
  private fun hintShapeOf(module: FirRegularClassSymbol) =
    hintShape.bind(module.constructType(emptyArray(), isMarkedNullable = false))

  private fun FirClassSymbol<*>.isHint(): Boolean =
    (origin as? FirDeclarationOrigin.Plugin)?.key == ModuleHintKey

  private fun FirClassSymbol<*>.isTypeIndex(): Boolean =
    (origin as? FirDeclarationOrigin.Plugin)?.key == ExpoTypeIndexKey

  private companion object {
    val hintShape = shape(ModuleHintShape::class)
    val typeIndexShape = shape(TypeIndexShape::class)

    /** The shape's stand-in for the member named after the package. */
    const val PACKAGE_MEMBER = "packageMember"
  }
}

/** A module hint, with nothing of its own: [module]'s return type names the module. */
@Shape
interface ModuleHintShape<M> {
  fun module(): M

  /** Declared under `package_<encoded package name>`, only with a package name. */
  fun packageMember()
}

/** The compilation's index, and the lookup of each package. */
@Shape
object TypeIndexShape : ExpoTypeIndexMirror() {
  // The body is the shape's alone: the backend writes the generated one.
  override fun find(className: String): Any? = null
}

@Mirror("io.github.expo.modules.v2.ExpoTypeIndex")
abstract class ExpoTypeIndexMirror {
  abstract fun find(className: String): Any?
}
