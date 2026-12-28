package io.github.expo.modules.v2.compiler.ir

import beverc.Dynamic
import beverc.ExprRef
import beverc.call
import beverc.callMember
import beverc.coerceTo
import beverc.get
import beverc.ir.IrTemplates
import beverc.ir.constructorRef
import beverc.ir.exprListRef
import beverc.ir.exprRef
import beverc.ir.functionRef
import beverc.ir.typeRef
import beverc.model.FunctionTemplate
import beverc.run
import beverc.set
import beverc.spread
import beverc.template
import beverc.typeArgs
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.JSModuleKey
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.createDispatchReceiverParameter
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.patchDeclarationParents
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.SpecialNames

/**
 * Writes the trampolines: the members the bridge calls by name in front of an exported function,
 * property or constructor. They exist only in IR, so they are declared with IR builders; what they
 * do - read the arguments, call the user's member, hand back its result - comes from beverc
 * templates.
 *
 * ```
 * fun add__trampoline$ExpoModulesV2(p0: Int, payloadLength: Int): Int {
 *   val args = Trampoline.arguments(payloadLength)
 *   var v1: List<String>
 *   try { v1 = args.next<List<String>>(type$0) } finally { args.finish() }
 *   return Trampoline.writeResult(this.add(p0, v1), type$1)
 * }
 * ```
 *
 * @param descriptors A trampoline body runs on every call, so an allocating descriptor is hoisted
 * into a static field of the module class - a `TypeDescriptor` says nothing about the module
 * instance. Shared with everything else that hoists descriptors into the same class, so the fields
 * are numbered once.
 */
internal class TrampolinePoet(
  private val context: IrPluginContext,
  private val symbols: SymbolFinder,
  private val descriptors: DescriptorFields,
) {
  private val irBuiltIns = context.irBuiltIns

  private val trampolineObject get() = exprRef(objectValue(symbols.classes.trampoline))
  private val bridgeObject get() = exprRef(objectValue(symbols.classes.bridge))

  fun functionTrampoline(
    moduleClass: IrClass,
    name: String,
    target: IrSimpleFunction,
    arguments: List<ValuePlan>,
    result: ValuePlan,
    returnsPromise: Boolean,
  ): IrSimpleFunction {
    val isAsync = target.isSuspend || returnsPromise
    val trampoline = declare(
      moduleClass,
      name,
      if (isAsync) irBuiltIns.unitType else returnTypeOf(result),
    )
    val (slots, payloadLength) = addArgumentParameters(trampoline, arguments)
    // Last, after payloadLength - the order `HostFunctionSpec::functionSignature` builds.
    val handle = if (isAsync) {
      trampoline.addValueParameter(
        Name.identifier(Identifiers.Literals.HANDLE_PARAMETER),
        symbols.classes.promiseHandle.owner.defaultType,
        IrDeclarationOrigin.DEFINED,
      )
    } else {
      null
    }

    val statements = mutableListOf<IrStatement>()
    val callArguments = argumentsInOrder(moduleClass, trampoline, arguments, slots, payloadLength, statements)

    val self = exprRef(trampoline.thisReceiver())
    val targetFunction = functionRef(target)
    val call = expression(
      template { -> self.get<Dynamic>().callMember<Dynamic>(targetFunction, *callArguments.spread<Any?>()) },
      trampoline,
    )
    if (handle != null && returnsPromise) {
      statements += subscribeToPromise(moduleClass, trampoline, handle, call, result)
    } else if (handle != null) {
      statements += startCoroutine(moduleClass, trampoline, handle, call, result)
    } else {
      finishWithResult(moduleClass, trampoline, call, result, statements)
    }

    trampoline.body = context.irFactory.createSyntheticBlockBody().apply {
      this.statements += statements
    }
    trampoline.patchDeclarationParents(moduleClass)
    return trampoline
  }

  /**
   * `handle.subscribeTo(<call>, <descriptor>, <buffered>)` - the async half for an export that
   * returns a `Promise<T>`. The body runs right here, on the calling JS thread, and the handle
   * settles with whatever the promise it returned settles with.
   */
  private fun subscribeToPromise(
    moduleClass: IrClass,
    trampoline: IrSimpleFunction,
    handle: IrValueParameter,
    call: IrExpression,
    result: ValuePlan,
  ): IrExpression {
    val promise = exprRef(handle)
    val subscribeTo = functionRef(symbols.functions.promiseSubscribeTo.owner)
    val returned = exprRef(call)
    val descriptor = exprRef(descriptors.read(moduleClass, result.type))
    val buffered = result.buffered
    return expression(
      template { ->
        promise.get<Dynamic>().callMember<Dynamic>(subscribeTo, returned.get<Dynamic>(), descriptor.get<Dynamic>(), buffered)
      },
      trampoline,
    )
  }

  /**
   * `handle.launch(<descriptor>, <buffered>) { <call> }` - the async half for a `suspend` export.
   *
   * Every buffered argument has already been read into a local by the time this runs, which is what
   * makes the shared binary buffer safe: it is thread-local and reused per call, and the coroutine
   * may resume on another thread entirely.
   *
   * The block is a real `suspend` lambda - an [IrFunctionExpressionImpl] over a function with
   * `isSuspend = true`, built here: a template has no suspend lambdas. `IrGenerationExtension` runs
   * before the JVM backend's coroutine lowering, so the state machine is built for us. Its result
   * type is `Any?`, so a primitive return boxes here and `PromiseHandle` converts it with the
   * descriptor it was handed.
   */
  private fun startCoroutine(
    moduleClass: IrClass,
    owner: IrSimpleFunction,
    handle: IrValueParameter,
    call: IrExpression,
    result: ValuePlan,
  ): IrExpression {
    val function = context.irFactory.buildSyntheticFun {
      name = SpecialNames.ANONYMOUS
      returnType = irBuiltIns.anyNType
      visibility = DescriptorVisibilities.LOCAL
      modality = Modality.FINAL
      isSuspend = true
      origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply {
      parent = owner
      body = context.irFactory.createSyntheticBlockBody().apply {
        this.statements += IrSyntheticReturnImpl(irBuiltIns.nothingType, symbol, call)
      }
    }
    val block = exprRef(
      IrSyntheticFunctionExpressionImpl(
        irBuiltIns.suspendFunctionN(0).typeWith(irBuiltIns.anyNType),
        function,
        IrStatementOrigin.LAMBDA,
      ),
    )

    val promise = exprRef(handle)
    val launch = functionRef(symbols.functions.promiseLaunch.owner)
    val descriptor = exprRef(descriptors.read(moduleClass, result.type))
    val buffered = result.buffered
    return expression(
      template { -> promise.get<Dynamic>().callMember<Dynamic>(launch, descriptor.get<Dynamic>(), buffered, block.get<Dynamic>()) },
      owner,
    )
  }

  fun constructorTrampoline(
    sharedClass: IrClass,
    name: String,
    constructor: IrConstructor,
    arguments: List<ValuePlan>,
  ): IrSimpleFunction {
    val trampoline = declare(
      sharedClass,
      name,
      sharedClass.defaultType,
      isStatic = true,
    )
    val (slots, payloadLength) = addArgumentParameters(trampoline, arguments)

    val statements = mutableListOf<IrStatement>()
    val callArguments = argumentsInOrder(sharedClass, trampoline, arguments, slots, payloadLength, statements)

    val newInstance = constructorRef(constructor)
    statements += returning(
      trampoline,
      expression(template { -> newInstance.call<Dynamic>(*callArguments.spread<Any?>()) }, trampoline),
    )

    trampoline.body = context.irFactory.createSyntheticBlockBody().apply {
      this.statements += statements
    }
    trampoline.patchDeclarationParents(sharedClass)
    return trampoline
  }

  fun propertyGetter(
    moduleClass: IrClass,
    name: String,
    property: IrProperty,
    plan: ValuePlan,
  ): IrSimpleFunction {
    val getter = declare(moduleClass, name, returnTypeOf(plan))
    val self = exprRef(getter.thisReceiver())
    val get = functionRef(requireNotNull(property.getter))
    val read = expression(template { -> self.get<Dynamic>().callMember<Dynamic>(get) }, getter)
    val statements = mutableListOf<IrStatement>()
    finishWithResult(moduleClass, getter, read, plan, statements)

    getter.body = context.irFactory.createSyntheticBlockBody().apply {
      this.statements += statements
    }
    getter.patchDeclarationParents(moduleClass)
    return getter
  }

  fun propertySetter(
    moduleClass: IrClass,
    name: String,
    property: IrProperty,
    plan: ValuePlan,
  ): IrSimpleFunction {
    val setter = declare(moduleClass, name, irBuiltIns.unitType)
    val parameter = setter.addValueParameter(
      Name.identifier(if (plan.buffered) "payloadLength" else "value"),
      if (plan.buffered) irBuiltIns.intType else plan.jniType,
      IrDeclarationOrigin.DEFINED,
    )

    val statements = mutableListOf<IrStatement>()
    val value = if (plan.buffered) {
      val locals = readBufferedArguments(moduleClass, setter, listOf(plan), parameter, statements)
      exprRef(locals.getValue(plan))
    } else {
      exprRef(fromSlot(moduleClass, setter, parameter, plan))
    }

    val self = exprRef(setter.thisReceiver())
    val set = functionRef(requireNotNull(property.setter))
    statements += expression(template { -> self.get<Dynamic>().callMember<Unit>(set, value.get<Dynamic>()) }, setter)

    setter.body = context.irFactory.createSyntheticBlockBody().apply {
      this.statements += statements
    }
    setter.patchDeclarationParents(moduleClass)
    return setter
  }

  private fun declare(
    owner: IrClass,
    name: String,
    returnType: IrType,
    isStatic: Boolean = false,
  ): IrSimpleFunction {
    val function = owner.addSyntheticFunction {
      this.name = Name.identifier(name)
      this.returnType = returnType
      // PUBLIC, never internal: the JVM mangles an internal name and GetMethodID would miss it.
      visibility = DescriptorVisibilities.PUBLIC
      modality = Modality.FINAL
      origin = IrDeclarationOrigin.GeneratedByPlugin(JSModuleKey)
    }
    if (!isStatic) {
      function.createDispatchReceiverParameter()
    }
    // Every trampoline is what the bridge calls by name.
    symbols.markCalledFromNative(function)
    return function
  }

  /** A JNI slot per unbuffered argument, `p<index>`, then `payloadLength` when any argument is buffered. */
  private fun addArgumentParameters(
    trampoline: IrSimpleFunction,
    arguments: List<ValuePlan>,
  ): Pair<List<IrValueParameter>, IrValueParameter?> {
    val slots = arguments.filter { !it.buffered }.map { plan ->
      trampoline.addValueParameter(
        Name.identifier("p${arguments.indexOf(plan)}"),
        plan.jniType,
        IrDeclarationOrigin.DEFINED,
      )
    }
    val payloadLength = if (arguments.any { it.buffered }) {
      trampoline.addValueParameter(Name.identifier("payloadLength"), irBuiltIns.intType, IrDeclarationOrigin.DEFINED)
    } else {
      null
    }
    return slots to payloadLength
  }

  /**
   * The arguments of the user's member, in its declared order: a buffered argument from the local
   * [readBufferedArguments] fills, the rest from their slots.
   */
  private fun argumentsInOrder(
    owner: IrClass,
    trampoline: IrSimpleFunction,
    arguments: List<ValuePlan>,
    slots: List<IrValueParameter>,
    payloadLength: IrValueParameter?,
    statements: MutableList<IrStatement>,
  ) = run {
    val locals = readBufferedArguments(owner, trampoline, arguments, payloadLength, statements)
    var nextSlot = 0
    exprListRef(
      arguments.map { plan ->
        if (plan.buffered) {
          val local = exprRef(locals.getValue(plan))
          expression(template { -> local.get<Dynamic>() }, trampoline)
        } else {
          fromSlot(owner, trampoline, slots[nextSlot++], plan)
        }
      },
    )
  }

  private fun returnTypeOf(plan: ValuePlan): IrType =
    if (plan.buffered) irBuiltIns.intType else plan.jniType

  /**
   * Declares a local per buffered value and fills them inside `try { } finally { args.finish() }`.
   *
   * The reads happen in declared order, which is the order the payload was written in. `finish` has
   * to run even when a read throws: a half-consumed payload must not leave references behind.
   *
   * The locals are declared here, not in the template: the call after the `try` reads them, from a
   * template of its own.
   */
  private fun readBufferedArguments(
    moduleClass: IrClass,
    owner: IrSimpleFunction,
    plans: List<ValuePlan>,
    payloadLength: IrValueParameter?,
    statements: MutableList<IrStatement>,
  ): Map<ValuePlan, IrVariable> {
    val buffered = plans.filter { it.buffered }
    if (buffered.isEmpty()) {
      return emptyMap()
    }
    val length = exprRef(
      requireNotNull(payloadLength) {
        "a buffered value needs a payloadLength parameter"
      },
    )

    val trampoline = trampolineObject
    val arguments = functionRef(symbols.functions.arguments.owner)
    val argsVariable = buildSyntheticVariable(
      parent = owner,
      origin = IrDeclarationOrigin.DEFINED,
      name = Name.identifier("args"),
      type = symbols.classes.trampolineArguments.owner.defaultType,
    ).apply {
      initializer = expression(
        template { -> trampoline.get<Dynamic>().callMember<Dynamic>(arguments, length.get<Int>()) },
        owner,
      )
    }
    statements += argsVariable
    val args = exprRef(argsVariable)

    val locals = LinkedHashMap<ValuePlan, IrVariable>()
    val reads = mutableListOf<IrExpression>()
    for (plan in buffered) {
      val local = buildSyntheticVariable(
        parent = owner,
        origin = IrDeclarationOrigin.DEFINED,
        name = Name.identifier("v${plans.indexOf(plan)}"),
        type = plan.type,
        isVar = true,
      )
      locals[plan] = local
      statements += local
      val variable = exprRef(local)
      val read = exprRef(readFromBuffer(moduleClass, owner, args, plan))
      reads += expression(template { -> variable.set(read.get<Dynamic>()) }, owner)
    }

    val readAll = exprListRef(reads)
    val finish = functionRef(symbols.functions.finish.owner)
    statements += IrTemplates.statements(
      template { ->
        try {
          readAll.run()
        } finally {
          args.get<Dynamic>().callMember<Unit>(finish)
        }
      },
      owner,
      context,
    )
    return locals
  }

  /**
   * One buffered value. A passthrough leaf uses its typed reader, which skips a converter lookup per
   * call; everything else goes through the descriptor-driven `next(schema)`.
   */
  private fun readFromBuffer(
    moduleClass: IrClass,
    owner: IrSimpleFunction,
    args: ExprRef,
    plan: ValuePlan,
  ): IrExpression {
    val type = typeRef(plan.type)
    plan.bufferReader?.let { name ->
      val reader = functionRef(symbols.functions.argumentsReader(name).owner)
      return expression(template { -> args.get<Dynamic>().callMember<Dynamic>(reader).coerceTo(type) }, owner)
    }
    val next = functionRef(symbols.functions.next.owner)
    val descriptor = exprRef(descriptors.read(moduleClass, plan.type))
    return expression(
      template { -> args.get<Dynamic>().callMember<Dynamic>(next, typeArgs(type), descriptor.get<Dynamic>()) },
      owner,
    )
  }

  /** A value that kept its JNI slot, converted to what the user's declaration says. */
  private fun fromSlot(
    moduleClass: IrClass,
    owner: IrSimpleFunction,
    parameter: IrValueParameter,
    plan: ValuePlan,
  ): IrExpression {
    val value = exprRef(parameter)
    val type = typeRef(plan.type)
    if (plan.passthrough) {
      return expression(template { -> value.get<Dynamic>().coerceTo(type) }, owner)
    }
    val bridge = bridgeObject
    val fromJni = functionRef(symbols.functions.fromJni.owner)
    val descriptor = exprRef(descriptors.read(moduleClass, plan.type))
    return expression(
      template { ->
        bridge.get<Dynamic>().callMember<Dynamic>(fromJni, value.get<Dynamic>(), descriptor.get<Dynamic>()).coerceTo(type)
      },
      owner,
    )
  }

  /** Appends the call and, unless the export returns `Unit`, the return of its bridge form. */
  private fun finishWithResult(
    moduleClass: IrClass,
    owner: IrSimpleFunction,
    call: IrExpression,
    plan: ValuePlan,
    statements: MutableList<IrStatement>,
  ) {
    if (plan.kind == ValueKind.UNIT) {
      statements += call
      return
    }

    val value = exprRef(call)
    val jniType = typeRef(plan.jniType)
    val result = when {
      plan.buffered -> {
        val trampoline = trampolineObject
        val writeResult = functionRef(symbols.functions.writeResult.owner)
        val descriptor = exprRef(descriptors.read(moduleClass, plan.type))
        template { ->
          trampoline.get<Dynamic>().callMember<Int>(writeResult, value.get<Dynamic>(), descriptor.get<Dynamic>())
        }
      }

      plan.passthrough -> template { -> value.get<Dynamic>().coerceTo(jniType) }

      else -> {
        val bridge = bridgeObject
        val toJni = functionRef(symbols.functions.toJni.owner)
        val descriptor = exprRef(descriptors.read(moduleClass, plan.type))
        template { ->
          bridge.get<Dynamic>().callMember<Dynamic>(toJni, value.get<Dynamic>(), descriptor.get<Dynamic>()).coerceTo(jniType)
        }
      }
    }
    statements += returning(owner, expression(result, owner))
  }

  private fun returning(function: IrSimpleFunction, value: IrExpression): IrStatement =
    IrSyntheticReturnImpl(irBuiltIns.nothingType, function.symbol, value)

  private fun expression(template: FunctionTemplate, scope: IrSimpleFunction): IrExpression =
    IrTemplates.expression(template, scope, context)

  private fun IrSimpleFunction.thisReceiver(): IrValueParameter =
    parameters.single { it.kind == IrParameterKind.DispatchReceiver }
}
