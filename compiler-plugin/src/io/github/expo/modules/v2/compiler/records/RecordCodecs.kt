package io.github.expo.modules.v2.compiler.records

import beverc.Dynamic
import beverc.Shape
import beverc.call
import beverc.callMember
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
import beverc.javaClass
import beverc.model.FunctionTemplate
import beverc.plugin.BevercPlugin
import beverc.plugin.bevercPlugin
import beverc.plugin.dsl.context.IrClassContext
import beverc.run
import beverc.shape
import beverc.spread
import beverc.template
import beverc.typeArgs
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.RecordKey
import io.github.expo.modules.v2.compiler.ir.DescriptorFields
import io.github.expo.modules.v2.compiler.ir.IrServices
import io.github.expo.modules.v2.compiler.ir.IrServicesProvider
import io.github.expo.modules.v2.compiler.ir.PerCompilation
import io.github.expo.modules.v2.compiler.ir.declaredBackingField
import io.github.expo.modules.v2.compiler.ir.declaredFunction
import io.github.expo.modules.v2.compiler.ir.dispatchReceiver
import io.github.expo.modules.v2.compiler.ir.IrSyntheticBlockImpl
import io.github.expo.modules.v2.compiler.ir.IrSyntheticGetValueImpl
import io.github.expo.modules.v2.compiler.ir.buildSyntheticVariable
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.util.properties
import org.jetbrains.kotlin.name.Name

/**
 * The codec of an `@Record` class, written with beverc:
 *
 * ```
 * Point                                    the user's class, + Record supertype
 * ├── RecordCodec$ExpoModulesV2            generated, private, : RecordCodec<Point>  (RecordCodecShape)
 * │   ├── <init>()
 * │   ├── recordClass: Class<Point>        override
 * │   ├── schema: RecordSchema             override
 * │   ├── encode(value, writer)            override
 * │   └── decode(reader): Point            override
 * └── Companion                            the user's, or generated when absent  (RecordCompanionShape)
 *     └── recordCodec$ExpoModulesV2: RecordCodec<Point> = RecordCodec$ExpoModulesV2()
 * ```
 *
 * The shapes declare all of it in FIR. The bodies come from templates, which take the type
 * descriptors the rest of the plugin builds as IR (see [DescriptorFields]).
 */
internal class RecordCodecs(services: IrServicesProvider) {
  private val bodies = PerCompilation(services, ::Bodies)

  val plugin: BevercPlugin = bevercPlugin {
    // Every record gets the marker interface, generic or not; one already declaring it keeps one.
    classesAnnotatedWith(RECORD_ANNOTATION, where = { it.isClass }) {
      supertypes(Identifiers.Classes.RecordInterface.asFqNameString())
    }

    // A generic record gets no codec: RecordCheckers reports it.
    classesAnnotatedWith(RECORD_ANNOTATION, where = { it.isClass && !it.isGeneric }) {
      nestedClass(
        CODEC_CLASS,
        shape(RecordCodecShape::class),
        RecordKey,
        typeArguments = { listOf(ownerType) },
      ) {
        property("recordClass") {
          val record = typeRef(owner.defaultType)
          template { -> record.javaClass() }
        }
        property("schema") { bodies[this].schema(owner, codecClass()) }
        function("encode") { bodies[this].encode(codecClass()) }
        function("decode") { bodies[this].decode(owner, codecClass()) }
      }

      companion(shape(RecordCompanionShape::class), RecordKey, typeArguments = { listOf(ownerType) }) {
        property(CODEC_PROPERTY) {
          val newCodec = constructorRef(codecClass().primaryConstructor!!)
          template { -> newCodec.call<Dynamic>() }
        }
      }
    }
  }

  private fun IrClassContext.codecClass(): IrClass =
    nestedClass(CODEC_CLASS) ?: error("${owner.name} has no $CODEC_CLASS")

  private class Field(
    val name: String,
    val type: IrType,
    val parameter: IrValueParameter,
  ) {
    val isOptional: Boolean get() = parameter.defaultValue != null

    /** `Int`/`Long`/`Float`/`Double`/`Boolean` (nullable or not), which the reader and writer take unboxed. */
    val primitive: String? = when (type.classOrNull?.owner?.kotlinFqName?.asString()) {
      "kotlin.Int" -> "Int"
      "kotlin.Long" -> "Long"
      "kotlin.Float" -> "Float"
      "kotlin.Double" -> "Double"
      "kotlin.Boolean" -> "Boolean"
      else -> null
    }
  }

  private class Bodies(private val services: IrServices) {
    private val context = services.context

    /** The descriptors of a codec's fields, kept in fields of the codec instance. */
    private val descriptors = DescriptorFields(
      context, services.symbols, services.poet, RecordKey, isStatic = false,
    )

    /**
     * `RecordSchema("Point", bufferSafe, RecordField("x", <descriptor>, isOptional), ...)`.
     *
     * A record crosses as a plain JavaScript object, so it carries no name there. This one only ever
     * reaches an error message, and the class's own name is what the reader is looking for.
     */
    fun schema(record: IrClass, codecClass: IrClass): FunctionTemplate {
      val scope = codecClass.declaredBackingField(Identifiers.Names.SCHEMA)
      val codecThis = codecClass.thisReceiver ?: error("${codecClass.name} has no dispatch receiver")

      val fields = exprListRef(
        recordFields(record).map { field ->
          val name = field.name
          val isOptional = field.isOptional
          val descriptor = exprRef(descriptors.read(codecClass, field.type, codecThis))
          val recordField = template { -> construct<RecordFieldMirror>(name, descriptor.get<Dynamic>(), isOptional) }
          IrTemplates.expression(recordField, scope, context)
        },
      )
      val name = record.name.asString()
      val bufferSafe = record.getAnnotation(Identifiers.FqNames.RECORD_ANNOTATION)
        ?.booleanArgument(Identifiers.Names.ARG_BUFFER_SAFE)
        ?: true
      return template { -> construct<RecordSchemaMirror>(name, bufferSafe, *fields.spread<RecordFieldMirror>()) }
    }

    /** `writer.write(value.x)` per field, with the field's descriptor unless the writer takes it unboxed. */
    fun encode(codecClass: IrClass): FunctionTemplate {
      val encode = codecClass.declaredFunction(Identifiers.Names.ENCODE)
      val codecThis = encode.dispatchReceiver()

      val writes = exprListRef(
        recordFields(codecClass.parentAsRecord()).map { field ->
          val name = field.name
          val write = if (field.primitive != null) {
            // `write(Int)` and `write(Int?)` both take an `Int`, and beverc's overload resolution does
            // not prefer the non-null one the way Kotlin does: name the overload instead.
            val writePrimitive = functionRef(
              services.symbols.functions.writePrimitive(field.type.classOrNull!!, field.type.isMarkedNullable()).owner
            )
            template { value: Dynamic, writer: Dynamic ->
              writer.callMember<Unit>(writePrimitive, value.getMember<Dynamic>(name))
            }
          } else {
            val descriptor = exprRef(descriptors.read(codecClass, field.type, codecThis))
            template { value: Dynamic, writer: Dynamic ->
              writer.callMember<Unit>("write", value.getMember<Dynamic>(name), descriptor.get<Dynamic>())
            }
          }
          IrTemplates.expression(write, encode, context)
        },
      )
      return template { -> writes.run() }
    }

    /**
     * `Point(reader.readInt(), reader.read<String>(<descriptor>), ...)`. A field with a default
     * reads only when `reader.readIsPresent()`, and otherwise takes the default, which may read the
     * fields before it: each field is a local, and the defaults read those.
     */
    fun decode(record: IrClass, codecClass: IrClass): FunctionTemplate {
      val decode = codecClass.declaredFunction(Identifiers.Names.DECODE)
      val codecThis = decode.dispatchReceiver()
      val constructor = record.primaryConstructor ?: error("${record.name} has no primary constructor")
      val newRecord = constructorRef(constructor)
      val fields = recordFields(record)

      fun Field.read(): IrExpression {
        val read = if (primitive != null) {
          val readPrimitive = "read$primitive" + if (type.isMarkedNullable()) "OrNull" else ""
          template { reader: Dynamic -> reader.callMember<Dynamic>(readPrimitive) }
        } else {
          val fieldType = typeRef(type)
          val descriptor = exprRef(descriptors.read(codecClass, type, codecThis))
          template { reader: Dynamic -> reader.callMember<Dynamic>("read", typeArgs(fieldType), descriptor.get<Dynamic>()) }
        }
        return IrTemplates.expression(read, decode, context)
      }

      if (fields.none { it.isOptional }) {
        val arguments = exprListRef(fields.map { it.read() })
        return template { -> newRecord.call<Dynamic>(*arguments.spread<Any?>()) }
      }

      // `{ val a = ...; val b = if (reader.readIsPresent()) ... else <default>; Point(a, b) }`
      val locals = mutableMapOf<IrValueDeclaration, IrValueDeclaration>()
      val statements = fields.map { field ->
        val read = exprRef(field.read())
        val initializer = if (field.isOptional) {
          val default = exprRef(requireNotNull(field.parameter.defaultValue).expression, locals.toMap())
          val fieldType = typeRef(field.type)
          val readOrDefault = template { reader: Dynamic ->
            (if (reader.callMember<Boolean>("readIsPresent")) read.get<Dynamic>() else default.get<Dynamic>())
              .coerceTo(fieldType)
          }
          IrTemplates.expression(readOrDefault, decode, context)
        } else {
          field.read()
        }
        buildSyntheticVariable(decode, IrDeclarationOrigin.DEFINED, field.parameter.name, field.type).also {
          it.initializer = initializer
          locals[field.parameter] = it
        }
      }
      val arguments = exprListRef(statements.map { IrSyntheticGetValueImpl(it.type, it.symbol) })
      val construct = IrTemplates.expression(
        template { -> newRecord.call<Dynamic>(*arguments.spread<Any?>()) },
        decode,
        context,
      )
      val decoded = exprRef(IrSyntheticBlockImpl(record.defaultType, statements = statements + construct))
      return template { -> decoded.get<Dynamic>() }
    }
  }

  companion object {
    private val RECORD_ANNOTATION = Identifiers.FqNames.RECORD_ANNOTATION.asString()
    private val CODEC_CLASS = Identifiers.Names.CODEC_CLASS.asString()
    private val CODEC_PROPERTY = Identifiers.Names.CODEC_PROPERTY.asString()

    /** The primary constructor's parameters, which RecordCheckers requires to be properties. */
    private fun recordFields(record: IrClass): List<Field> {
      val constructor = record.primaryConstructor ?: return emptyList()
      val properties = record.properties.mapTo(mutableSetOf()) { it.name }
      return constructor.parameters
        .filter { it.kind == IrParameterKind.Regular && it.name in properties }
        .map { Field(it.name.asString(), it.type, it) }
    }

    private fun IrClass.parentAsRecord(): IrClass = parent as IrClass

    private fun IrConstructorCall.booleanArgument(name: Name): Boolean? {
      val parameter = symbol.owner.parameters
        .firstOrNull { it.kind == IrParameterKind.Regular && it.name == name }
        ?: return null
      return (arguments[parameter.indexInParameters] as? IrConst)?.value as? Boolean
    }
  }
}

/**
 * `RecordCodec$ExpoModulesV2`, nested in every `@Record` class; `T` is the record. The members are
 * generated final, and [RecordCodecs] fills their bodies.
 */
@Shape
private abstract class RecordCodecShape<T> : RecordCodecMirror<T> {
  abstract override val recordClass: Class<T>
  abstract override val schema: RecordSchemaMirror

  abstract override fun encode(value: T, writer: RecordWriterMirror)

  abstract override fun decode(reader: RecordReaderMirror): T
}

/**
 * What the record's companion gets: the codec, read by the type index and module discovery. When the
 * record has no companion, one is generated with this shape's private constructor.
 *
 * Public, unlike the codec class, because the type index reads it from another class.
 */
@Shape
abstract class RecordCompanionShape<T> private constructor() {
  @Suppress("PropertyName")
  abstract val `recordCodec$ExpoModulesV2`: RecordCodecMirror<T>
}
