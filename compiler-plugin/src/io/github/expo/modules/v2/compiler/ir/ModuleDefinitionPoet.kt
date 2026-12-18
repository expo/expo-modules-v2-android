package io.github.expo.modules.v2.compiler.ir

import beverc.Dynamic
import beverc.arg
import beverc.callMember
import beverc.construct
import beverc.get
import beverc.ir.IrTemplates
import beverc.ir.exprListRef
import beverc.ir.exprRef
import beverc.ir.typeRef
import beverc.javaClass
import beverc.model.FunctionTemplate
import beverc.run
import beverc.spread
import beverc.template
import io.github.expo.modules.v2.compiler.definitions.ModuleBuilderMirror
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.util.defaultType

/**
 * Writes the body of a definition object's `define`, for a module or a shared object, from templates:
 *
 * ```
 * override fun define(builder: ModuleBuilder) {
 *   builder.function("add", AnyType(TypeDescriptor.Int, false), ..., returns = ..., methodName = "add")
 *   builder.property("count", AnyType(CommonDescriptors.INT_BOXED_NULL, false), true, "count")
 *   builder.event("changed", AnyType(MathUtils.type$0, false))
 * }
 * ```
 *
 * The descriptors are read from the static fields of [fill]'s `owner`, which its trampolines share.
 */
internal class ModuleDefinitionPoet(
  private val context: IrPluginContext,
  private val descriptors: DescriptorFields,
) {
  fun fill(
    define: IrSimpleFunction,
    owner: IrClass,
    exported: List<Exported>,
    sharedClasses: List<ExportedSharedClass> = emptyList(),
  ) {
    val declarations = exported.map { export ->
      when (export) {
        is ExportedFunction -> declareFunction(export, owner, define)
        is ExportedProperty -> declareProperty(export, owner, define)
        is ExportedEvent -> declareEvent(export, owner, define)
      }
    } + sharedClasses.map { declareSharedClass(it, owner, define) }

    val statements = exprListRef(declarations.map { IrTemplates.expression(it, define, context) })
    define.fillBody(template { -> statements.run() }, context)
  }

  /** `builder.function("add", AnyType(...), ..., returns = AnyType(...), methodName = "add")` */
  private fun declareFunction(export: ExportedFunction, owner: IrClass, define: IrSimpleFunction): FunctionTemplate {
    val jsName = export.jsName
    val methodName = methodNameOf(export)
    val arguments = anyTypesOf(export.arguments, owner, define)
    val result = exprRef(anyTypeOf(export.result, owner, define))
    if (export.isAsync) {
      return template { builder: ModuleBuilderMirror ->
        builder.callMember<Unit>(
          "function",
          jsName,
          *arguments.spread<AnyTypeMirror>(),
          arg("returns", result.get<AnyTypeMirror>()),
          arg("methodName", methodName),
          arg("isAsync", true),
        )
      }
    }
    return template { builder: ModuleBuilderMirror ->
      builder.callMember<Unit>(
        "function",
        jsName,
        *arguments.spread<AnyTypeMirror>(),
        arg("returns", result.get<AnyTypeMirror>()),
        arg("methodName", methodName),
      )
    }
  }

  /** `builder.sharedClass("Klass", Klass::class.java, AnyType(...), ..., trampolineName = "...")` */
  private fun declareSharedClass(
    export: ExportedSharedClass,
    owner: IrClass,
    define: IrSimpleFunction,
  ): FunctionTemplate {
    val jsName = export.jsName
    val sharedType = typeRef(export.sharedClass.defaultType)
    val arguments = anyTypesOf(export.arguments, owner, define)
    val trampolineName = export.trampolineName
    return template { builder: ModuleBuilderMirror ->
      builder.callMember<Unit>(
        "sharedClass",
        jsName,
        sharedType.javaClass(),
        *arguments.spread<AnyTypeMirror>(),
        arg("trampolineName", trampolineName),
      )
    }
  }

  /** `builder.property("count", AnyType(...), mutable, "count", AnyType(...)[, constant = true])` */
  private fun declareProperty(export: ExportedProperty, owner: IrClass, define: IrSimpleFunction): FunctionTemplate {
    val jsName = export.jsName
    val type = exprRef(anyTypeOf(export.getterPlan, owner, define))
    val mutable = export.property.isVar
    val propertyName = propertyNameOf(export)
    val setterType = exprRef(anyTypeOf(export.setterPlan ?: export.getterPlan, owner, define))
    if (export.isConstant) {
      return template { builder: ModuleBuilderMirror ->
        builder.callMember<Unit>(
          "property",
          jsName,
          type.get<AnyTypeMirror>(),
          mutable,
          propertyName,
          setterType.get<AnyTypeMirror>(),
          true,
        )
      }
    }
    return template { builder: ModuleBuilderMirror ->
      builder.callMember<Unit>("property", jsName, type.get<AnyTypeMirror>(), mutable, propertyName, setterType.get<AnyTypeMirror>())
    }
  }

  /** `builder.event("changed", AnyType(...))` */
  private fun declareEvent(export: ExportedEvent, owner: IrClass, define: IrSimpleFunction): FunctionTemplate {
    val jsName = export.jsName
    val payload = exprRef(anyTypeOf(export.payload, owner, define))
    return template { builder: ModuleBuilderMirror -> builder.callMember<Unit>("event", jsName, payload.get<AnyTypeMirror>()) }
  }

  private fun anyTypesOf(plans: List<ValuePlan>, owner: IrClass, define: IrSimpleFunction) =
    exprListRef(plans.map { anyTypeOf(it, owner, define) })

  /** `AnyType(descriptor, useBuffer)`, the descriptor shared with [owner]'s trampolines. */
  private fun anyTypeOf(plan: ValuePlan, owner: IrClass, define: IrSimpleFunction): IrExpression {
    val descriptor = exprRef(descriptors.read(owner, plan.type))
    val buffered = plan.buffered
    return IrTemplates.expression(
      template { -> construct<AnyTypeMirror>(descriptor.get<Dynamic>(), buffered) },
      define,
      context,
    )
  }

  /** The JVM method the bridge resolves: the user's own when no trampoline stands in front of it. */
  private fun methodNameOf(export: ExportedFunction): String =
    export.trampolineName ?: export.function.name.asString()

  /** `ModuleBuilder` derives the JVM accessor names from this, including the `is` prefix rule. */
  private fun propertyNameOf(export: ExportedProperty): String =
    export.trampolineBase ?: export.property.name.asString()
}
