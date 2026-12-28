package io.github.expo.modules.v2.compiler.definitions

import beverc.Shape
import beverc.fir.bind
import beverc.fir.callableNames
import beverc.fir.createConstructorsFromShape
import beverc.fir.createFunctionsFromShape
import beverc.fir.supertypesOf
import beverc.model.ClassShape
import beverc.shape
import io.github.expo.modules.v2.compiler.ExpoDefinitionKey
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.fir.canCarryAViewDefinition
import io.github.expo.modules.v2.compiler.fir.containingClass
import io.github.expo.modules.v2.compiler.fir.hasExpoSharedObjectAnnotation
import io.github.expo.modules.v2.compiler.fir.isExpoModule
import io.github.expo.modules.v2.compiler.fir.isExpoView
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirDeclarationOrigin
import org.jetbrains.kotlin.fir.extensions.FirDeclarationGenerationExtension
import org.jetbrains.kotlin.fir.extensions.MemberGenerationContext
import org.jetbrains.kotlin.fir.extensions.NestedClassGenerationContext
import org.jetbrains.kotlin.fir.plugin.createNestedClass
import org.jetbrains.kotlin.fir.symbols.impl.FirClassLikeSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.constructType
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name

/**
 * Declares the definition of every `@ExpoModule`, `@ExpoView` and `@ExpoSharedObject` class, as a
 * public nested object - outside the instance, so the registry, discovery and other definitions read
 * it from the class alone:
 *
 * ```
 * Showcase                                         @ExpoModule
 * └── object ModuleDefinition$ExpoModulesV2        : ModuleDefinition<Showcase>
 *     ├── createModule(): Showcase                 Showcase(), or the object itself
 *     ├── views(): List<ViewDefinition>            the views' own definitions
 *     └── define(builder: ModuleBuilder)           the exports
 *
 * CardView                                         @ExpoView
 * └── object ViewDefinition$ExpoModulesV2          : ViewDefinition
 *     └── createView(context: Any): Any            CardView(context as Context)
 *
 * Item                                             @ExpoSharedObject
 * └── object SharedObjectDefinition$ExpoModulesV2  : SharedObjectDefinition
 *     └── define(builder: ModuleBuilder)           the exports
 * ```
 *
 * Public, and declared here rather than in IR, so the objects are in the class's metadata and a later
 * compilation - the app's `discoveredExpoPackages()`, or a module listing a view from a library - can
 * name them. Their supertypes and members come from the shapes below; the backend fills the bodies. A declaration of a shape its checker rejects gets nothing,
 * so no generated member can trip over it.
 */
class ExpoDefinitionGenerator(session: FirSession) : FirDeclarationGenerationExtension(session) {
  /** Each definition's shape, bound to the class it is declared in. */
  private enum class Kind(val objectName: Name, val shape: ClassShape, val isGeneric: Boolean) {
    MODULE(Identifiers.Names.MODULE_DEFINITION_OBJECT, shape(ModuleDefinitionShape::class), isGeneric = true),
    VIEW(Identifiers.Names.VIEW_DEFINITION_OBJECT, shape(ViewDefinitionShape::class), isGeneric = false),
    SHARED_OBJECT(
      Identifiers.Names.SHARED_OBJECT_DEFINITION_OBJECT,
      shape(SharedObjectDefinitionShape::class),
      isGeneric = false,
    ),
  }

  override fun getNestedClassifiersNames(
    classSymbol: FirClassSymbol<*>,
    context: NestedClassGenerationContext,
  ): Set<Name> = setOfNotNull(classSymbol.definitionKind()?.objectName)

  override fun generateNestedClassLikeDeclaration(
    owner: FirClassSymbol<*>,
    name: Name,
    context: NestedClassGenerationContext,
  ): FirClassLikeSymbol<*>? {
    val kind = owner.definitionKind()?.takeIf { it.objectName == name } ?: return null
    // An object, which a shape with a type parameter cannot be: only its supertypes come from the shape.
    return createNestedClass(owner, name, ExpoDefinitionKey, ClassKind.OBJECT) {
      visibility = Visibilities.Public
      supertypesOf(kind.bound(owner)).forEach(::superType)
    }.symbol
  }

  override fun generateConstructors(context: MemberGenerationContext): List<FirConstructorSymbol> {
    val owner = context.owner
    val kind = owner.generatedKind() ?: return emptyList()
    val declaring = owner.declaringClass() ?: return emptyList()
    // The backend writes the body: the superclass takes the definition's name, class and so on.
    return createConstructorsFromShape(owner, kind.bound(declaring), ExpoDefinitionKey).map { it.symbol }
  }

  override fun getCallableNamesForClass(
    classSymbol: FirClassSymbol<*>,
    context: MemberGenerationContext,
  ): Set<Name> = classSymbol.generatedKind()?.shape?.callableNames.orEmpty()

  override fun generateFunctions(
    callableId: CallableId,
    context: MemberGenerationContext?,
  ): List<FirNamedFunctionSymbol> {
    val owner = context?.owner ?: return emptyList()
    val kind = owner.generatedKind() ?: return emptyList()
    val declaring = owner.declaringClass() ?: return emptyList()
    return createFunctionsFromShape(owner, kind.bound(declaring), callableId.callableName, ExpoDefinitionKey)
      .map { it.symbol }
  }

  /** The shape of [kind], its type parameter, if any, bound to the class [declaring] the definition. */
  private fun Kind.bound(declaring: FirClassSymbol<*>) =
    if (isGeneric) shape.bind(typeOf(declaring)) else shape.bind()

  /**
   * The definition this user class gets, or null. A class marked both `@ExpoModule` and
   * `@ExpoSharedObject` is reported by the checkers and gets neither.
   */
  private fun FirClassSymbol<*>.definitionKind(): Kind? {
    if (isGeneratedByUs() || !canNestAnObject()) {
      return null
    }
    val module = isExpoModule(session)
    val sharedObject = hasExpoSharedObjectAnnotation(session)
    return when {
      module && sharedObject -> null
      module && isConcrete(allowObject = true) -> Kind.MODULE
      sharedObject && isConcrete(allowObject = false) -> Kind.SHARED_OBJECT
      isExpoView(session) && canCarryAViewDefinition(session) -> Kind.VIEW
      else -> null
    }
  }

  /** Which definition this is, when it is one of the objects declared here. */
  private fun FirClassSymbol<*>.generatedKind(): Kind? {
    if (!isGeneratedByUs()) {
      return null
    }
    return Kind.entries.firstOrNull { it.objectName == name }
  }

  private fun FirClassSymbol<*>.isGeneratedByUs(): Boolean =
    (origin as? FirDeclarationOrigin.Plugin)?.key == ExpoDefinitionKey

  /** An object cannot be nested in an inner or local class. */
  private fun FirClassSymbol<*>.canNestAnObject(): Boolean {
    val regular = this as? FirRegularClassSymbol ?: return false
    return !regular.rawStatus.isInner && !regular.classId.isLocal
  }

  /** A class the definition can create, or describe: not abstract, sealed or generic. */
  private fun FirClassSymbol<*>.isConcrete(allowObject: Boolean): Boolean {
    val regular = this as? FirRegularClassSymbol ?: return false
    val kindAllowed = classKind == ClassKind.CLASS || (allowObject && classKind == ClassKind.OBJECT)
    val modality = regular.rawStatus.modality
    return kindAllowed &&
      typeParameterSymbols.isEmpty() &&
      modality != Modality.ABSTRACT &&
      modality != Modality.SEALED
  }

  private fun FirClassSymbol<*>.declaringClass(): FirClassSymbol<*>? =
    containingClass() as? FirClassSymbol<*>

  private fun typeOf(owner: FirClassSymbol<*>): ConeKotlinType =
    owner.constructType(emptyArray(), isMarkedNullable = false)
}

/*
 * The definitions' shapes: public, as the objects are, with the private constructor every object has.
 * The objects themselves are declared with FIR's builder (see generateNestedClassLikeDeclaration).
 */

/** `ModuleDefinition$ExpoModulesV2`, of the module [M]. */
@Shape
abstract class ModuleDefinitionShape<M> private constructor() : ModuleDefinitionMirror<M>() {
  abstract override fun createModule(): M

  abstract override fun views(): List<ViewDefinitionMirror>

  abstract override fun define(builder: ModuleBuilderMirror)
}

/** `ViewDefinition$ExpoModulesV2` */
@Shape
abstract class ViewDefinitionShape private constructor() : ViewDefinitionMirror() {
  abstract override fun createView(context: Any): Any
}

/** `SharedObjectDefinition$ExpoModulesV2` */
@Shape
abstract class SharedObjectDefinitionShape private constructor() : SharedObjectDefinitionMirror() {
  abstract override fun define(builder: ModuleBuilderMirror)
}
