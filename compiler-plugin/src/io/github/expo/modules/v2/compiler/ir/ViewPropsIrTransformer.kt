package io.github.expo.modules.v2.compiler.ir

import beverc.Dynamic
import beverc.This
import beverc.call
import beverc.callMember
import beverc.construct
import beverc.get
import beverc.getField
import beverc.ir.IrTemplates
import beverc.ir.constructorRef
import beverc.ir.exprListRef
import beverc.ir.exprRef
import beverc.ir.fieldRef
import beverc.ir.functionRef
import beverc.ir.typeRef
import beverc.javaClass
import beverc.model.FunctionTemplate
import beverc.run
import beverc.set
import beverc.setField
import beverc.template
import beverc.typeArgs
import io.github.expo.modules.v2.compiler.BufferChoice
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.ViewPropsKey
import io.github.expo.modules.v2.compiler.viewprops.PropsMaskMirror
import io.github.expo.modules.v2.compiler.viewprops.ViewPropSpecMirror
import io.github.expo.modules.v2.compiler.viewprops.ViewPropsInputMirror
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.createDispatchReceiverParameter
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.ir.util.patchDeclarationParents
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.name.Name

/**
 * Fills the decoder the FIR extension declared for a `@ViewProps` class, and adds the members that
 * read and write the props' fields to the class itself (see [ViewPropsDecoderGenerator][
 * io.github.expo.modules.v2.compiler.viewprops.ViewPropsDecoderGenerator]). The bodies are beverc
 * templates; the members added here, and the decoder's constructor, whose superclass takes arguments,
 * are declared with IR builders:
 *
 * ```
 * // In CardProps, whose prop fields stop being final. A prop type with no shared descriptor gets a
 * // static `type$N` field, as a module's function types do (see DescriptorFields):
 * private val type$0: TypeDescriptor = Parametrized(List::class.java, false, arrayOf(STRING), ListConverterFactory)
 *
 * fun applyTouched$ExpoModulesV2(input: ViewPropsInput, defaults: CardProps): CardProps {
 *   val next = super<Cloneable>.clone() as CardProps
 *   var touched = input.nextTouched(0)
 *   while (touched >= 0) {
 *     when (touched) {
 *       0 -> next.title = input.bufferedString(0, this.title, defaults.title)
 *       1 -> next.radius = input.double(1, this.radius, defaults.radius)
 *       2 -> next.tags = input.buffered(2, this.tags, defaults.tags, type$0)
 *     }
 *     touched = input.nextTouched(touched + 1)
 *   }
 *   return next
 * }
 *
 * fun changedMask$ExpoModulesV2(new: CardProps, out: PropsMask) {
 *   if (this.title != new.title) out.set(0)
 *   if (this.radius != new.radius) out.set(1)
 * }
 * ```
 */
class ViewPropsIrTransformer(
  private val context: IrPluginContext,
  private val symbols: SymbolFinder,
  private val poet: TypeDescriptorPoet,
) : IrVisitorVoid() {
  /**
   * How generated code reads a prop from `ViewPropsInput`: the name of the reader. A generic reader
   * converts the value, so it also takes the prop's descriptor, as `TrampolineArguments.next` does.
   */
  private enum class Reader(val functionName: String, val isGeneric: Boolean) {
    DOUBLE("double", false),
    FLOAT("float", false),
    INT("int", false),
    LONG("long", false),
    BOOLEAN("boolean", false),
    BUFFERED_STRING("bufferedString", false),
    BUFFERED("buffered", true),
    SLOT("slot", true),
  }

  private class Prop(
    val index: Int,
    val name: String,
    val field: IrField,
    val type: IrType,
    val buffered: Boolean,
    val reader: Reader,
    /** Whether a change is found by reference, as `ViewPropsInput` does for collections. */
    val comparesByReference: Boolean,
  )

  private val irBuiltIns = context.irBuiltIns
  private val policy = TransportPolicy(context, symbols)

  /** The props class's static `type$N` fields, read by its decoder and by `applyTouched`. */
  private val descriptors = DescriptorFields(context, symbols, poet, ViewPropsKey, isStatic = true)

  override fun visitElement(element: IrElement) {
    element.acceptChildrenVoid(this)
  }

  override fun visitClass(declaration: IrClass) {
    declaration.acceptChildrenVoid(this)

    if (!declaration.hasAnnotation(Identifiers.Classes.ViewPropsAnnotation)) {
      return
    }

    val nested = declaration.declarations.filterIsInstance<IrClass>()
    val decoderClass = nested.firstOrNull { it.name == Identifiers.Names.VIEW_PROPS_DECODER_CLASS } ?: return
    val companion = nested.firstOrNull { it.isCompanion } ?: return

    generate(declaration, decoderClass, companion)
  }

  private fun generate(propsClass: IrClass, decoderClass: IrClass, companion: IrClass) {
    val props = propsOf(propsClass)
    // Only the generated code sets them, on a clone that no other thread has seen yet.
    props.forEach { it.field.isFinal = false }

    val applyTouched = addApplyTouched(propsClass, props)
    val changedMask = addChangedMask(propsClass, props)

    val defaultsField = addDefaultsField(propsClass, decoderClass)
    fillDecoderConstructor(propsClass, decoderClass, props)
    fillDefaults(decoderClass, defaultsField)
    fillApplyTouched(decoderClass, applyTouched, defaultsField)
    fillChangedMask(decoderClass, changedMask)
    fillCompanion(decoderClass, companion)
  }

  private fun propsOf(propsClass: IrClass): List<Prop> =
    propsClass.viewProps().mapIndexed { index, (property, field) -> planProp(index, property, field) }

  private fun planProp(index: Int, property: IrProperty, field: IrField): Prop {
    val type = field.type
    val kind = policy.kindOf(type)
    check(kind !in UNSUPPORTED_KINDS) {
      "@ViewProps does not support the prop type ${type.classOrNull?.owner?.kotlinFqName} " +
        "(${property.name}) - a ${kind.name.lowercase()} cannot be held between commits"
    }

    // A scalar crosses raw, unboxed, also when it is nullable: `null` crosses as a reset. The rest
    // ride the buffer as the arguments of a function do.
    val buffered = when (kind) {
      ValueKind.UNBOXED_SCALAR, ValueKind.BOXED_SCALAR -> false
      else -> policy.plan(type, BufferChoice.AUTO, Crossing.INBOUND).buffered
    }

    val reader = when {
      kind == ValueKind.UNBOXED_SCALAR -> when (type.classOrNull?.owner?.kotlinFqName?.asString()) {
        "kotlin.Double" -> Reader.DOUBLE
        "kotlin.Float" -> Reader.FLOAT
        "kotlin.Int" -> Reader.INT
        "kotlin.Long" -> Reader.LONG
        "kotlin.Boolean" -> Reader.BOOLEAN
        else -> error("Unexpected scalar type ${type.classOrNull?.owner?.kotlinFqName}")
      }

      buffered && kind == ValueKind.STRING && !type.isMarkedNullable() -> Reader.BUFFERED_STRING
      buffered -> Reader.BUFFERED
      else -> Reader.SLOT
    }

    return Prop(
      index = index,
      name = property.name.asString(),
      field = field,
      type = type,
      buffered = buffered,
      reader = reader,
      comparesByReference = kind in REFERENCE_KINDS,
    )
  }

  /** `fun applyTouched$ExpoModulesV2(input: ViewPropsInput, defaults: CardProps): CardProps` */
  private fun addApplyTouched(propsClass: IrClass, props: List<Prop>): IrSimpleFunction {
    val propsType = propsClass.defaultType
    val function = declare(propsClass, Identifiers.Names.APPLY_TOUCHED_HELPER, propsType)
    val self = function.dispatchReceiver()
    val input = function.addValueParameter(
      Name.identifier("input"),
      symbols.classes.viewPropsInput.owner.defaultType,
      IrDeclarationOrigin.DEFINED,
    )
    function.addValueParameter(Name.identifier("defaults"), propsType, IrDeclarationOrigin.DEFINED)

    // A template cannot call `super<Cloneable>.clone()`, and the branches below read `next` and
    // `touched`, which they could not see as locals of another template. So both are declared here.
    val clone = IrSyntheticCallImpl(
      type = irBuiltIns.anyType,
      symbol = symbols.functions.clone,
      superQualifierSymbol = symbols.classes.cloneable,
    ).apply {
      arguments[0] = self.get()
    }
    val nextVariable = buildSyntheticVariable(
      parent = function,
      origin = IrDeclarationOrigin.DEFINED,
      name = Name.identifier("next"),
      type = propsType,
    ).apply {
      initializer = IrSyntheticTypeOperatorCallImpl(propsType, IrTypeOperator.CAST, propsType, clone)
    }
    val touchedVariable = buildSyntheticVariable(
      parent = function,
      origin = IrDeclarationOrigin.DEFINED,
      name = Name.identifier("touched"),
      type = irBuiltIns.intType,
      isVar = true,
    ).apply {
      initializer = expression(template { input: ViewPropsInputMirror, _: Dynamic -> input.nextTouched(0) }, function)
    }
    val next = exprRef(nextVariable)
    val touched = exprRef(touchedVariable)

    // `when { touched == 0 -> next.title = ...; touched == 1 -> ... }`, a `tableswitch` on the JVM.
    // `nextTouched` returns only the indices of props, so it needs no `else`.
    val switch = context.flatWhen(
      irBuiltIns.unitType,
      props.map { prop ->
        val index = prop.index
        val field = fieldRef(prop.field)
        val read = exprRef(expression(read(propsClass, prop), function))
        expression(template { -> touched.get<Int>() == index }, function) to
          expression(template { -> next.get<Dynamic>().setField(field, read.get<Dynamic>()) }, function)
      },
    )
    val branches = exprListRef(listOf(switch))
    // Parameters bind from the end: `input`, then `defaults`.
    val loop = template { input: ViewPropsInputMirror, _: Dynamic ->
      while (touched.get<Int>() >= 0) {
        branches.run()
        // One call after the `when`, not one in each branch.
        touched.set(input.nextTouched(touched.get<Int>() + 1))
      }
    }

    function.body = context.irFactory.createSyntheticBlockBody().apply {
      statements += nextVariable
      statements += touchedVariable
      statements += IrTemplates.statements(loop, function, context)
      statements += IrSyntheticReturnImpl(irBuiltIns.nothingType, function.symbol, nextVariable.get())
    }
    function.patchDeclarationParents(propsClass)
    return function
  }

  /**
   * `input.<reader>(index, this.<prop>, defaults.<prop>)`, with the prop's `type$N` last for a generic
   * reader.
   */
  private fun read(propsClass: IrClass, prop: Prop): FunctionTemplate {
    val reader = prop.reader.functionName
    val index = prop.index
    val field = fieldRef(prop.field)
    if (!prop.reader.isGeneric) {
      return template { self: This, input: ViewPropsInputMirror, defaults: Dynamic ->
        input.callMember<Dynamic>(reader, index, self.getField<Dynamic>(field), defaults.getField<Dynamic>(field))
      }
    }

    val type = typeRef(prop.type)
    val descriptor = exprRef(descriptors.read(propsClass, prop.type))
    return template { self: This, input: ViewPropsInputMirror, defaults: Dynamic ->
      input.callMember<Dynamic>(
        reader,
        typeArgs(type),
        index,
        self.getField<Dynamic>(field),
        defaults.getField<Dynamic>(field),
        descriptor.get<Dynamic>(),
      )
    }
  }

  /**
   * `fun changedMask$ExpoModulesV2(new: CardProps, out: PropsMask)`, called on the old props:
   * `if (this.title != new.title) out.set(0)` for each prop.
   */
  private fun addChangedMask(propsClass: IrClass, props: List<Prop>): IrSimpleFunction {
    val function = declare(propsClass, Identifiers.Names.CHANGED_MASK_HELPER, irBuiltIns.unitType)
    function.addValueParameter(Name.identifier("new"), propsClass.defaultType, IrDeclarationOrigin.DEFINED)
    function.addValueParameter(
      Name.identifier("out"),
      symbols.classes.propsMask.owner.defaultType,
      IrDeclarationOrigin.DEFINED,
    )

    val checks = exprListRef(
      props.map { prop ->
        val index = prop.index
        val field = fieldRef(prop.field)
        val check = if (prop.comparesByReference) {
          template { self: This, new: Dynamic, out: PropsMaskMirror ->
            if (self.getField<Dynamic>(field) !== new.getField<Dynamic>(field)) out.set(index)
          }
        } else {
          template { self: This, new: Dynamic, out: PropsMaskMirror ->
            if (self.getField<Dynamic>(field) != new.getField<Dynamic>(field)) out.set(index)
          }
        }
        expression(check, function)
      },
    )
    function.fillBody(template { -> checks.run() }, context)
    function.patchDeclarationParents(propsClass)
    return function
  }

  /** The decoder's `private val defaults$ExpoModulesV2 = CardProps()`. */
  private fun addDefaultsField(propsClass: IrClass, decoderClass: IrClass): IrField {
    val constructor = propsClass.primaryConstructor
      ?: error("@ViewProps class ${propsClass.name} has no primary constructor")
    val newProps = constructorRef(constructor)
    return context.irFactory.buildSyntheticField {
      name = Identifiers.Names.DEFAULTS_FIELD
      type = propsClass.defaultType
      visibility = DescriptorVisibilities.PRIVATE
      isFinal = true
      origin = IrDeclarationOrigin.GeneratedByPlugin(ViewPropsKey)
    }.apply {
      parent = decoderClass
      // Every parameter has a default, so the call names none of them.
      initializer = context.irFactory.createSyntheticExpressionBody(
        expression(template { -> newProps.call<Dynamic>() }, this),
      )
      decoderClass.declarations.add(0, this)
    }
  }

  /**
   * `<init>() { super(CardProps::class.java, ViewPropSpec("title", AnyType(STRING, true)), ...);
   * <instance initializers> }`. Nothing registers the decoder here: `discoveredExpoTypes()` indexes it.
   *
   * A template's constructor calls the superclass's constructor without arguments, so the delegating
   * call is built here, from templates of its arguments.
   */
  private fun fillDecoderConstructor(propsClass: IrClass, decoderClass: IrClass, props: List<Prop>) {
    val constructor = decoderClass.constructors.singleOrNull() ?: return
    val specType = symbols.classes.viewPropSpec.owner.defaultType

    val specs = props.map { prop ->
      val name = prop.name
      val buffered = prop.buffered
      val descriptor = exprRef(descriptors.read(propsClass, prop.type))
      val spec = template { ->
        construct<ViewPropSpecMirror>(name, construct<AnyTypeMirror>(descriptor.get<Dynamic>(), buffered))
      }
      expression(spec, constructor)
    }
    val propsType = typeRef(propsClass.defaultType)

    val superCall = IrSyntheticDelegatingConstructorCallImpl(
      type = irBuiltIns.unitType,
      symbol = symbols.constructors.generatedViewPropsDecoder,
      typeArgumentsCount = 1,
    ).apply {
      typeArguments[0] = propsClass.defaultType
      val parameters = symbol.owner.parameters.filter { it.kind == IrParameterKind.Regular }
      arguments[parameters[0].indexInParameters] = expression(template { -> propsType.javaClass() }, constructor)
      arguments[parameters[1].indexInParameters] = IrSyntheticVarargImpl(
        type = irBuiltIns.arrayClass.typeWith(specType),
        varargElementType = specType,
        elements = specs,
      )
    }

    constructor.body = context.irFactory.createSyntheticBlockBody().apply {
      statements += superCall
      statements += IrSyntheticInstanceInitializerCallImpl(decoderClass.symbol, irBuiltIns.unitType)
    }
  }

  /** `override fun defaults(): CardProps = defaults$ExpoModulesV2` */
  private fun fillDefaults(decoderClass: IrClass, defaultsField: IrField) {
    val defaults = fieldRef(defaultsField)
    decoderClass.declaredFunction(Identifiers.Names.DEFAULTS)
      .fillBody(template { self: This -> self.getField<Dynamic>(defaults) }, context)
  }

  /** `override fun applyTouched(base, input) = base.applyTouched$ExpoModulesV2(input, defaults$ExpoModulesV2)` */
  private fun fillApplyTouched(decoderClass: IrClass, helper: IrSimpleFunction, defaultsField: IrField) {
    val applyTouched = functionRef(helper)
    val defaults = fieldRef(defaultsField)
    decoderClass.declaredFunction(Identifiers.Names.APPLY_TOUCHED).fillBody(
      template { self: This, base: Dynamic, input: Dynamic ->
        base.callMember<Dynamic>(applyTouched, input, self.getField<Dynamic>(defaults))
      },
      context,
    )
  }

  /** `override fun changedMask(old, new, out) = old.changedMask$ExpoModulesV2(new, out)` */
  private fun fillChangedMask(decoderClass: IrClass, helper: IrSimpleFunction) {
    val changedMask = functionRef(helper)
    decoderClass.declaredFunction(Identifiers.Names.CHANGED_MASK).fillBody(
      template { old: Dynamic, new: Dynamic, out: Dynamic -> old.callMember<Unit>(changedMask, new, out) },
      context,
    )
  }

  /** `val viewPropsDecoder$ExpoModulesV2 = ViewPropsDecoder$ExpoModulesV2()` */
  private fun fillCompanion(decoderClass: IrClass, companion: IrClass) {
    companion.constructors.singleOrNull()?.let { constructor ->
      if (constructor.body == null) {
        IrTemplates.constructorBody(constructor, null, context)
      }
    }

    val property = companion.declarations
      .filterIsInstance<IrProperty>()
      .firstOrNull { it.name == Identifiers.Names.VIEW_PROPS_DECODER_PROPERTY }
      ?: return
    val backingField = property.backingField ?: return
    val newDecoder = constructorRef(decoderClass.constructors.single())
    backingField.initializer = context.irFactory.createSyntheticExpressionBody(
      expression(template { -> newDecoder.call<Dynamic>() }, backingField),
    )
    property.generateDefaultPropertyGetter(context.irFactory)
  }

  private fun declare(owner: IrClass, name: Name, returnType: IrType): IrSimpleFunction =
    owner.addSyntheticFunction {
      this.name = name
      this.returnType = returnType
      visibility = DescriptorVisibilities.PUBLIC
      modality = Modality.FINAL
      origin = IrDeclarationOrigin.GeneratedByPlugin(ViewPropsKey)
    }.apply {
      createDispatchReceiverParameter()
    }

  private fun expression(template: FunctionTemplate, scope: IrDeclarationParent): IrExpression =
    IrTemplates.expression(template, scope, context)

  private companion object {
    /** Kinds that hold a live JavaScript value or are no value at all. */
    val UNSUPPORTED_KINDS = setOf(
      ValueKind.UNIT,
      ValueKind.JS_HANDLE,
      ValueKind.TYPED_ARRAY,
      ValueKind.FUNCTION,
    )

    /** Kinds that `ViewPropsInput` compares by reference: comparing them by value costs O(n). */
    val REFERENCE_KINDS = setOf(
      ValueKind.LIST,
      ValueKind.MAP,
      ValueKind.SET,
      ValueKind.COLLECTION,
      ValueKind.ARRAY,
      ValueKind.PRIMITIVE_ARRAY,
    )
  }
}

/**
 * The props of a `@ViewProps` class, in index order: its own properties with a backing field. The
 * decoder and `PropsDiffIrTransformer` both index the props by this list, so they agree.
 */
internal fun IrClass.viewProps(): List<Pair<IrProperty, IrField>> =
  declarations
    .filterIsInstance<IrProperty>()
    .filter { !it.isFakeOverride && !it.isDelegated }
    .mapNotNull { property ->
      property.backingField?.takeIf { !it.isStatic }?.let { property to it }
    }
