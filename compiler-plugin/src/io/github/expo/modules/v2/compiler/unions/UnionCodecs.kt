package io.github.expo.modules.v2.compiler.unions

import beverc.Dynamic
import beverc.Mirror
import beverc.Shape
import beverc.call
import beverc.castTo
import beverc.coerceTo
import beverc.construct
import beverc.get
import beverc.getMember
import beverc.ir.IrTemplates
import beverc.ir.constructorRef
import beverc.ir.exprListRef
import beverc.ir.exprRef
import beverc.ir.functionRef
import beverc.ir.typeRef
import beverc.isInstanceOf
import beverc.javaClass
import beverc.model.FunctionTemplate
import beverc.objectInstance
import beverc.plugin.BevercPlugin
import beverc.plugin.bevercPlugin
import beverc.plugin.dsl.GeneratedClassBuilder
import beverc.plugin.dsl.MembersBuilder
import beverc.plugin.dsl.context.IrClassContext
import beverc.plugin.selection.ClassInfo
import beverc.model.ClassShape
import beverc.shape
import beverc.spread
import beverc.template
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.UnionKey
import io.github.expo.modules.v2.compiler.ir.DescriptorFields
import io.github.expo.modules.v2.compiler.ir.IrServices
import io.github.expo.modules.v2.compiler.ir.IrServicesProvider
import io.github.expo.modules.v2.compiler.ir.PerCompilation
import io.github.expo.modules.v2.compiler.ir.TransportPolicy
import io.github.expo.modules.v2.compiler.ir.UnionVariant
import io.github.expo.modules.v2.compiler.ir.declaredBackingField
import io.github.expo.modules.v2.compiler.ir.declaredFunction
import io.github.expo.modules.v2.compiler.ir.flatWhen
import io.github.expo.modules.v2.compiler.ir.unionVariants
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.ir.util.primaryConstructor

/**
 * The codec of an `@Union` type, written with beverc:
 *
 * ```
 * Dimension                                 the user's sealed type, + Union supertype
 * ├── UnionCodec$ExpoModulesV2              generated, : UnionCodec<Dimension>   (UnionCodecShape)
 * │   ├── <init>()
 * │   ├── unionClass: Class<Dimension>      override
 * │   ├── schema: UnionSchema               override
 * │   ├── indexOf(value): Int               override
 * │   ├── unwrap(value): Any?               override
 * │   └── wrap(index, payload): Dimension   override
 * └── Companion                             the user's, or generated when absent   (UnionCompanionShape)
 *     └── unionCodec$ExpoModulesV2: UnionCodec<Dimension> = UnionCodec$ExpoModulesV2()
 * ```
 *
 * The bodies go through the variants in declaration order (see [unionVariants]):
 *
 * ```
 * indexOf(value) = when { value is A -> 0; value is B -> 1; else -> -1 }
 * unwrap(value)  = when { value is A -> (value as A).property; value is B -> value; else -> null }
 * wrap(index, payload) = when { index == 0 -> A(payload as T); index == 1 -> payload as B; else -> noSuchVariant(...) }
 * ```
 *
 * A codec has to be checked against a sealed hierarchy whose modality FIR has not resolved yet when it
 * declares members, so a non-sealed `@Union` still gets one; UnionCheckers reports it, and the
 * compilation stops before its bodies would be filled.
 */
internal class UnionCodecs(services: IrServicesProvider) {
  private val bodies = PerCompilation(services, ::Bodies)

  val plugin: BevercPlugin = bevercPlugin {
    // An interface or class without type parameters; only a sealed one gets past UnionCheckers.
    val canCarryACodec = { info: ClassInfo ->
      (info.isInterface || info.isClass) && !info.isGeneric
    }

    classesAnnotatedWith(UNION_ANNOTATION, where = canCarryACodec) {
      supertypes(Identifiers.Classes.UnionInterface.asFqNameString())
    }

    // A class nested in an interface is public on the JVM whatever it declares, so only a sealed class
    // gets to hide its codec.
    classesAnnotatedWith(UNION_ANNOTATION, where = { canCarryACodec(it) && it.isInterface }) {
      codec(shape(PublicUnionCodecShape::class))
    }
    classesAnnotatedWith(UNION_ANNOTATION, where = { canCarryACodec(it) && it.isClass }) {
      codec(shape(UnionCodecShape::class))
    }
  }

  private fun MembersBuilder.codec(codecShape: ClassShape) {
    nestedClass(CODEC_CLASS, codecShape, UnionKey, typeArguments = { listOf(ownerType) }) {
      fill()
    }
    companion(shape(UnionCompanionShape::class), UnionKey, typeArguments = { listOf(ownerType) }) {
      property(CODEC_PROPERTY) {
        val newCodec = constructorRef(codecClass().primaryConstructor!!)
        template { -> newCodec.call<Dynamic>() }
      }
    }
  }

  private fun GeneratedClassBuilder.fill() {
    property("unionClass") {
      val union = typeRef(owner.defaultType)
      template { -> union.javaClass() }
    }
    property("schema") { bodies[this].schema(owner, codecClass()) }
    function("indexOf") { bodies[this].indexOf(owner, codecClass()) }
    function("unwrap") { bodies[this].unwrap(owner, codecClass()) }
    function("wrap") { bodies[this].wrap(owner, codecClass()) }
  }

  private fun IrClassContext.codecClass(): IrClass =
    nestedClass(CODEC_CLASS) ?: error("${owner.name} has no $CODEC_CLASS")

  private class Bodies(services: IrServices) {
    private val context = services.context
    private val symbols = services.symbols
    private val policy = TransportPolicy(context, symbols)

    /** The descriptors of the variants' values, kept in fields of the codec instance. */
    private val descriptors = DescriptorFields(context, symbols, services.poet, UnionKey, isStatic = false)

    /**
     * `UnionSchema("Dimension", sameBridge, UnionVariant("A", <descriptor>), UnionVariant("C", null), ...)`.
     *
     * A union crosses as one of its variants, so it carries no name in JavaScript. This one only reaches
     * error messages, where the type's own name is what the reader is looking for.
     */
    fun schema(union: IrClass, codecClass: IrClass): FunctionTemplate {
      val scope = codecClass.declaredBackingField(Identifiers.Names.SCHEMA)
      val codecThis = codecClass.thisReceiver ?: error("${codecClass.name} has no dispatch receiver")
      val variants = exprListRef(
        unionVariants(union).map { variant ->
          val tag = variant.tag
          val valueType = variant.valueType
          val entry = if (valueType != null) {
            val descriptor = exprRef(descriptors.read(codecClass, valueType, codecThis))
            template { -> construct<UnionVariantMirror>(tag, descriptor.get<Dynamic>()) }
          } else {
            template { -> construct<UnionVariantMirror>(tag, null) }
          }
          IrTemplates.expression(entry, scope, context)
        },
      )
      val name = union.name.asString()
      val sameBridge = policy.sameBridgeOf(union) != null
      return template { -> construct<UnionSchemaMirror>(name, sameBridge, *variants.spread<UnionVariantMirror>()) }
    }

    /** `when { value is A -> 0; value is B -> 1; ...; else -> -1 }` */
    fun indexOf(union: IrClass, codecClass: IrClass): FunctionTemplate {
      val function = codecClass.declaredFunction(Identifiers.Names.INDEX_OF)
      val branches = unionVariants(union).mapIndexed { index, variant ->
        val variantName = variant.variantClass.kotlinFqName.asString()
        expression(template { value: Dynamic -> value.isInstanceOf(variantName) }, function) to
          expression(template { -> index }, function)
      }
      val chosen = exprRef(context.flatWhen(context.irBuiltIns.intType, branches, expression(template { -> -1 }, function)))
      return template { -> chosen.get<Int>() }
    }

    /** `when { value is A -> (value as A).property; value is B -> value; ...; else -> null }` */
    fun unwrap(union: IrClass, codecClass: IrClass): FunctionTemplate {
      val function = codecClass.declaredFunction(Identifiers.Names.UNWRAP)
      val branches = unionVariants(union).mapNotNull { variant ->
        val variantName = variant.variantClass.kotlinFqName.asString()
        val payload = when (variant.form) {
          UnionVariant.Form.VALUE -> {
            val property = variant.property?.name?.asString() ?: return@mapNotNull null
            template { value: Dynamic -> value.castTo(variantName).getMember<Any?>(property) }
          }

          UnionVariant.Form.RECORD -> template { value: Dynamic -> value }

          // An `object` crosses as its tag alone.
          UnionVariant.Form.OBJECT -> return@mapNotNull null
        }
        expression(template { value: Dynamic -> value.isInstanceOf(variantName) }, function) to
          expression(payload, function)
      }
      val anyN = context.irBuiltIns.anyNType
      val chosen = exprRef(context.flatWhen(anyN, branches, expression(template { -> null }, function)))
      return template { -> chosen.get<Any?>() }
    }

    /**
     * `when { index == 0 -> A(payload as T); index == 1 -> payload as B; index == 2 -> C;
     * else -> noSuchVariant("Dimension", index) }`
     */
    fun wrap(union: IrClass, codecClass: IrClass): FunctionTemplate {
      val function = codecClass.declaredFunction(Identifiers.Names.WRAP)
      val name = union.name.asString()
      val noSuchVariant = functionRef(symbols.functions.noSuchVariant.owner)

      val branches = unionVariants(union).withIndex().mapNotNull { (at, variant) ->
        val wrapped = when (variant.form) {
          UnionVariant.Form.VALUE -> {
            val constructor = variant.variantClass.primaryConstructor ?: return@mapNotNull null
            val valueType = typeRef(variant.valueType ?: return@mapNotNull null)
            val newVariant = constructorRef(constructor)
            template { payload: Any? -> newVariant.call<Dynamic>(payload.coerceTo(valueType)) }
          }

          UnionVariant.Form.RECORD -> {
            val variantType = typeRef(variant.variantClass.defaultType)
            template { payload: Any? -> payload.coerceTo(variantType) }
          }

          UnionVariant.Form.OBJECT -> {
            val variantName = variant.variantClass.kotlinFqName.asString()
            template { -> objectInstance(variantName) }
          }
        }
        expression(template { index: Int, _: Any? -> index == at }, function) to expression(wrapped, function)
      }
      val none = expression(template { index: Int, _: Any? -> noSuchVariant.call<Nothing>(name, index) }, function)
      val chosen = exprRef(context.flatWhen(union.defaultType, branches, none))
      return template { -> chosen.get<Dynamic>() }
    }

    private fun expression(template: FunctionTemplate, scope: IrDeclarationParent): IrExpression =
      IrTemplates.expression(template, scope, context)
  }

  private companion object {
    val UNION_ANNOTATION = Identifiers.FqNames.UNION_ANNOTATION.asString()
    val CODEC_CLASS = Identifiers.Names.UNION_CODEC_CLASS.asString()
    val CODEC_PROPERTY = Identifiers.Names.UNION_CODEC_PROPERTY.asString()
  }
}

@Mirror("io.github.expo.modules.v2.unions.UnionCodec")
interface UnionCodecMirror<T> {
  val unionClass: Class<T>
  val schema: UnionSchemaMirror

  fun indexOf(value: T): Int

  fun unwrap(value: T): Any?

  fun wrap(index: Int, payload: Any?): T
}

@Mirror("io.github.expo.modules.v2.unions.UnionSchema")
interface UnionSchemaMirror

@Mirror("io.github.expo.modules.v2.unions.UnionVariant")
interface UnionVariantMirror

/** `UnionCodec$ExpoModulesV2` in a sealed class: private, like the record codec. */
@Shape
private abstract class UnionCodecShape<T> : UnionCodecMirror<T> {
  abstract override val unionClass: Class<T>
  abstract override val schema: UnionSchemaMirror

  abstract override fun indexOf(value: T): Int

  abstract override fun unwrap(value: T): Any?

  abstract override fun wrap(index: Int, payload: Any?): T
}

/** `UnionCodec$ExpoModulesV2` in a sealed interface, where a nested class is public anyway. */
@Shape
abstract class PublicUnionCodecShape<T> : UnionCodecMirror<T> {
  abstract override val unionClass: Class<T>
  abstract override val schema: UnionSchemaMirror

  abstract override fun indexOf(value: T): Int

  abstract override fun unwrap(value: T): Any?

  abstract override fun wrap(index: Int, payload: Any?): T
}

/** What the union's companion gets: the codec, read by the type index. */
@Shape
abstract class UnionCompanionShape<T> private constructor() {
  @Suppress("PropertyName")
  abstract val `unionCodec$ExpoModulesV2`: UnionCodecMirror<T>
}
