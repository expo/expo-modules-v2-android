package io.github.expo.modules.v2.compiler.ir

import beverc.Dynamic
import beverc.callMember
import beverc.get
import beverc.ir.IrTemplates
import beverc.ir.exprRef
import beverc.ir.functionRef
import beverc.ir.typeRef
import beverc.template
import beverc.typeArgs
import io.github.expo.modules.v2.compiler.EventBindingOrigin
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.util.kotlinFqName

/**
 * Binds every `@Event` property to its JavaScript name and payload type by wrapping its initializer:
 *
 * ```
 * val onChanged = event<Change>(...)
 * // becomes
 * val onChanged = EventSupport.bind(event<Change>(...), "changed", type$0, false)
 * ```
 *
 * `event<T>(...)` already ties the event to its owner (it is a member of `ExpoObject`); the wrap
 * adds what only the plugin knows - the name and the transport of the payload - and records the
 * event on its owner at its declaration index, which is how the native side refers to it. The
 * descriptor is hoisted into a static field, so constructing an instance allocates nothing beyond
 * the event itself.
 */
internal class EventBinder(
  private val context: IrPluginContext,
  private val symbols: SymbolFinder,
  private val descriptors: DescriptorFields,
) {
  fun bind(owner: IrClass, events: List<ExportedEvent>) {
    for (export in events) {
      val field = export.property.backingField
        ?: error("@Event: ${owner.kotlinFqName}.${export.property.name} has no backing field")
      val body = field.initializer
        ?: error("@Event: ${owner.kotlinFqName}.${export.property.name} has no initializer")

      val bind = functionRef(symbols.functions.bindEvent.owner)
      val support = exprRef(objectValue(symbols.classes.eventSupport))
      val payload = typeRef(export.payload.type)
      val event = exprRef(body.expression)
      val jsName = export.jsName
      val descriptor = exprRef(descriptors.read(owner, export.payload.type))
      val buffered = export.payload.buffered
      val bound = template { ->
        support.get<Dynamic>().callMember<Dynamic>(
          bind,
          typeArgs(payload),
          event.get<Dynamic>(),
          jsName,
          descriptor.get<Dynamic>(),
          buffered,
        )
      }
      // The origin marks the wrap for the test dumps.
      val bindCall = IrTemplates.expression(bound, field, context, EventBindingOrigin)
      body.expression = bindCall
    }
  }
}
