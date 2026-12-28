package io.github.expo.modules.v2.compiler.viewprops

import beverc.Shape
import beverc.fir.bind
import beverc.fir.callableNames
import beverc.fir.createCompanionObjectFromShape
import beverc.fir.createConstructorsFromShape
import beverc.fir.createFunctionsFromShape
import beverc.fir.createNestedClassFromShape
import beverc.fir.createPropertiesFromShape
import beverc.fir.memberNameSet
import beverc.shape
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.ViewPropsKey
import io.github.expo.modules.v2.compiler.fir.canCarryAViewPropsDecoder
import io.github.expo.modules.v2.compiler.fir.containingClass
import io.github.expo.modules.v2.compiler.fir.isViewProps
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirDeclarationOrigin
import org.jetbrains.kotlin.fir.declarations.utils.isCompanion
import org.jetbrains.kotlin.fir.extensions.FirDeclarationGenerationExtension
import org.jetbrains.kotlin.fir.extensions.MemberGenerationContext
import org.jetbrains.kotlin.fir.extensions.NestedClassGenerationContext
import org.jetbrains.kotlin.fir.symbols.impl.FirClassLikeSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirConstructorSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.constructType
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames

/**
 * Declares the decoder of a `@ViewProps` class, from the shapes at the bottom of this file:
 *
 * ```
 * CardProps                                   the user's class, + Cloneable (ViewPropsSupertypeGenerator)
 * ├── ViewPropsDecoder$ExpoModulesV2          generated, private   (ViewPropsDecoderShape)
 * │   ├── <init>()
 * │   ├── defaults(): CardProps                override
 * │   ├── changedMask(old, new, out)           override
 * │   └── applyTouched(base, input): CardProps override
 * └── Companion                               the user's, or generated when absent   (ViewPropsCompanionShape)
 *     └── viewPropsDecoder$ExpoModulesV2: ViewPropsDecoder<CardProps>
 * ```
 *
 * Which classes get one is a question for the session (a value class or a `@Record` does not), which
 * beverc's class selection cannot ask, so this is a FIR extension of its own that only takes the
 * declarations from beverc. Their bodies, and the members that read and write the props' fields,
 * `applyTouched$ExpoModulesV2` and `changedMask$ExpoModulesV2`, come in IR (ViewPropsIrTransformer).
 */
class ViewPropsDecoderGenerator(session: FirSession) : FirDeclarationGenerationExtension(session) {
  private val decoderShape = shape(ViewPropsDecoderShape::class)
  private val companionShape = shape(ViewPropsCompanionShape::class)

  override fun getNestedClassifiersNames(
    classSymbol: FirClassSymbol<*>,
    context: NestedClassGenerationContext,
  ): Set<Name> {
    if (!classSymbol.carriesADecoder()) {
      return emptySet()
    }

    return buildSet {
      add(Identifiers.Names.VIEW_PROPS_DECODER_CLASS)

      if ((classSymbol as? FirRegularClassSymbol)?.companionObjectSymbol == null) {
        add(SpecialNames.DEFAULT_NAME_FOR_COMPANION_OBJECT)
      }
    }
  }

  override fun generateNestedClassLikeDeclaration(
    owner: FirClassSymbol<*>,
    name: Name,
    context: NestedClassGenerationContext,
  ): FirClassLikeSymbol<*>? {
    if (!owner.carriesADecoder()) {
      return null
    }

    return when (name) {
      Identifiers.Names.VIEW_PROPS_DECODER_CLASS ->
        createNestedClassFromShape(owner, name, decoderShape.bind(propsType(owner)), ViewPropsKey).symbol

      SpecialNames.DEFAULT_NAME_FOR_COMPANION_OBJECT ->
        createCompanionObjectFromShape(owner, companionShape.bind(propsType(owner)), ViewPropsKey).symbol

      else -> null
    }
  }

  override fun generateConstructors(context: MemberGenerationContext): List<FirConstructorSymbol> {
    val owner = context.owner
    val props = owner.containingProps() ?: return emptyList()
    val constructors = when {
      // Filled in IR: its superclass takes the props' class and specs.
      owner.isGeneratedDecoderClass() ->
        createConstructorsFromShape(owner, decoderShape.bind(propsType(props)), ViewPropsKey)

      owner.isGeneratedByUs() && owner.isCompanion ->
        createConstructorsFromShape(
          owner,
          companionShape.bind(propsType(props)),
          ViewPropsKey,
          generateDelegatedNoArgConstructorCall = true,
        )

      else -> emptyList()
    }
    return constructors.map { it.symbol }
  }

  override fun getCallableNamesForClass(
    classSymbol: FirClassSymbol<*>,
    context: MemberGenerationContext,
  ): Set<Name> = when {
    classSymbol.isGeneratedDecoderClass() -> decoderShape.callableNames

    classSymbol.isCompanionOfViewProps() -> buildSet {
      addAll(companionShape.memberNameSet)
      // A user-declared companion already has its own constructor.
      if (classSymbol.isGeneratedByUs()) {
        add(SpecialNames.INIT)
      }
    }

    else -> emptySet()
  }

  override fun generateProperties(
    callableId: CallableId,
    context: MemberGenerationContext?,
  ): List<FirPropertySymbol> {
    val owner = context?.owner ?: return emptyList()
    if (!owner.isCompanionOfViewProps()) {
      return emptyList()
    }
    val props = owner.containingProps() ?: return emptyList()
    return createPropertiesFromShape(owner, companionShape.bind(propsType(props)), callableId.callableName, ViewPropsKey)
      .map { it.symbol }
  }

  override fun generateFunctions(
    callableId: CallableId,
    context: MemberGenerationContext?,
  ): List<FirNamedFunctionSymbol> {
    val owner = context?.owner ?: return emptyList()
    if (!owner.isGeneratedDecoderClass()) {
      return emptyList()
    }
    val props = owner.containingProps() ?: return emptyList()
    return createFunctionsFromShape(owner, decoderShape.bind(propsType(props)), callableId.callableName, ViewPropsKey)
      .map { it.symbol }
  }

  private fun FirClassSymbol<*>.carriesADecoder(): Boolean =
    isViewProps(session) && canCarryAViewPropsDecoder(session)

  private fun FirClassSymbol<*>.isGeneratedByUs(): Boolean =
    (origin as? FirDeclarationOrigin.Plugin)?.key == ViewPropsKey

  private fun FirClassSymbol<*>.isGeneratedDecoderClass(): Boolean =
    isGeneratedByUs() && name == Identifiers.Names.VIEW_PROPS_DECODER_CLASS

  private fun FirClassSymbol<*>.isCompanionOfViewProps(): Boolean =
    isCompanion && containingProps()?.carriesADecoder() == true

  private fun FirClassSymbol<*>.containingProps(): FirClassSymbol<*>? =
    containingClass() as? FirClassSymbol<*>

  private fun propsType(props: FirClassSymbol<*>): ConeKotlinType =
    props.constructType(emptyArray(), isMarkedNullable = false)
}

/** `ViewPropsDecoder$ExpoModulesV2`, private to the props class. */
@Shape
private abstract class ViewPropsDecoderShape<P> : GeneratedViewPropsDecoderMirror<P>() {
  abstract override fun defaults(): P

  abstract override fun changedMask(old: P, new: P, out: PropsMaskMirror)

  abstract override fun applyTouched(base: P, input: ViewPropsInputMirror): P
}

/** What the props' companion gets: the decoder, read by `viewPropsDecoderFor<P>()` and the type index. */
@Shape
abstract class ViewPropsCompanionShape<P> private constructor() {
  @Suppress("PropertyName")
  abstract val `viewPropsDecoder$ExpoModulesV2`: ViewPropsDecoderMirror<P>
}
