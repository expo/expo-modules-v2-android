package io.github.expo.modules.v2.compiler.ir

import beverc.Dynamic
import beverc.call
import beverc.get
import beverc.ir.constructorRef
import beverc.ir.exprListRef
import beverc.ir.exprRef
import beverc.ir.functionRef
import beverc.ir.typeRef
import beverc.javaClass
import beverc.model.FunctionTemplate
import beverc.spread
import beverc.template
import beverc.typeArgs
import io.github.expo.modules.v2.compiler.Identifiers
import io.github.expo.modules.v2.compiler.JSModuleKey
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.util.isObject
import org.jetbrains.kotlin.ir.util.isSubclassOf
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid

/**
 * Fills the definition of every `@ExpoModule` class - the nested object `ModuleDefinition$ExpoModulesV2`
 * that `ExpoDefinitionGenerator` declares:
 *
 * ```
 * object ModuleDefinition$ExpoModulesV2 : ModuleDefinition<MathUtils>(MathUtils::class.java, "MathUtils") {
 *   override fun createModule(): MathUtils = MathUtils()      // or the object itself
 *   override fun views(): List<ViewDefinition> = listOf(CardView.ViewDefinition$ExpoModulesV2)
 *   override fun define(builder: ModuleBuilder) { builder.function(...); ... }
 * }
 * ```
 *
 * The module class keeps what JNI calls on the instance: its trampolines, the descriptor fields they
 * share with `define`, and its bound events. Alongside its members, `define` names the shared classes
 * the module exposes: those nested inside it, and those listed in `classes = [...]`.
 */
internal class ExpoModuleIrTransformer(
  private val symbols: SymbolFinder,
  private val context: IrPluginContext,
  private val poet: TypeDescriptorPoet,
) : IrVisitorVoid() {
  private val policy = TransportPolicy(context, symbols)
  private val members = ExportedMembers(policy)
  private val sharedClasses = SharedClassExports(policy)
  private val descriptors = DescriptorFields(context, symbols, poet, JSModuleKey, isStatic = true)
  private val trampolines = ExportedTrampolines(context, symbols, descriptors)
  private val events = EventBinder(context, symbols, descriptors)
  private val definition = ModuleDefinitionPoet(context, descriptors)

  override fun visitElement(element: IrElement) {
    element.acceptChildrenVoid(this)
  }

  override fun visitClass(declaration: IrClass) {
    declaration.acceptChildrenVoid(this)

    val annotation = declaration.getAnnotation(Identifiers.FqNames.EXPO_MODULE_ANNOTATION)
      ?: return
    val definitionObject = declaration.definitionObject(Identifiers.Names.MODULE_DEFINITION_OBJECT)
      ?: error(
        "@ExpoModule ${declaration.kotlinFqName} has no generated module definition - the frontend " +
          "should have rejected its shape"
      )

    val exported = members.of(declaration)
    trampolines.generate(declaration, exported)
    events.bind(declaration, exported.filterIsInstance<ExportedEvent>())

    val moduleType = typeRef(declaration.defaultType)
    val jsName = jsNameOf(declaration, annotation)
    context.fillDefinitionConstructor(
      definitionObject,
      symbols.constructors.moduleDefinition,
      arguments = listOf(template { -> moduleType.javaClass() }, template { -> jsName }),
      superTypeArguments = listOf(declaration.defaultType),
    )
    definitionObject.definitionFunction(Identifiers.Names.CREATE_MODULE).fillBody(createModule(declaration), context)
    definitionObject.definitionFunction(Identifiers.Names.VIEWS).fillBody(views(declaration, annotation), context)
    definition.fill(
      define = definitionObject.definitionFunction(Identifiers.Names.DEFINE),
      owner = declaration,
      exported = exported,
      sharedClasses = sharedClassesOf(declaration, annotation),
    )
  }

  /** The object itself, or a call to the no-argument constructor the frontend made sure of. */
  private fun createModule(moduleClass: IrClass): FunctionTemplate {
    if (moduleClass.isObject) {
      val module = exprRef(objectValue(moduleClass.symbol))
      return template { -> module.get<Dynamic>() }
    }
    val constructor = moduleClass.constructors.firstOrNull { constructor ->
      constructor.parameters.none { it.kind == IrParameterKind.Regular && it.defaultValue == null }
    } ?: error("@ExpoModule ${moduleClass.kotlinFqName} has no no-argument constructor")
    val newModule = constructorRef(constructor)
    return template { -> newModule.call<Dynamic>() }
  }

  /** `listOf<ViewDefinition>(CardView.ViewDefinition$ExpoModulesV2, ...)`: the definitions of the module's views. */
  private fun views(moduleClass: IrClass, annotation: IrConstructorCall): FunctionTemplate {
    val listOf = functionRef(symbols.functions.listOf.owner)
    val viewDefinition = typeRef(symbols.classes.viewDefinition.owner.defaultType)
    val definitions = exprListRef(
      viewsOf(moduleClass, annotation).map { view ->
        objectValue(symbols.definitionObject(view, Identifiers.Names.VIEW_DEFINITION_OBJECT))
      },
    )
    return template { -> listOf.call<Dynamic>(typeArgs(viewDefinition), *definitions.spread<Any?>()) }
  }

  private fun jsNameOf(moduleClass: IrClass, annotation: IrConstructorCall): String =
    annotation.stringArgument(Identifiers.Names.ARG_NAME)
      ?.takeIf { it.isNotEmpty() }
      ?: moduleClass.name.asString()

  private fun sharedClassesOf(
    moduleClass: IrClass,
    annotation: IrConstructorCall,
  ): List<ExportedSharedClass> =
    exposedSharedObjectsOf(moduleClass, annotation).mapNotNull(sharedClasses::describe)

  /**
   * The shared classes nested in the module and those listed in `classes = [...]`. Those JavaScript
   * can construct are exposed on the module object.
   */
  private fun exposedSharedObjectsOf(moduleClass: IrClass, annotation: IrConstructorCall): List<IrClass> {
    val nested = moduleClass.declarations
      .filterIsInstance<IrClass>()
      .filter { it.isSubclassOf(symbols.classes.sharedObject.owner) }

    val listed = annotation.classReferenceArgument(Identifiers.Names.ARG_CLASSES)

    return (nested + listed)
      .distinct()
      .filter { it.hasAnnotation(Identifiers.FqNames.SHARED_OBJECT_ANNOTATION) }
  }

  /**
   * The views of the module: those listed in `views = [...]`, then the `@ExpoView` classes nested in
   * it, in declaration order. Listed first, so the module's default view is the first one listed.
   */
  private fun viewsOf(moduleClass: IrClass, annotation: IrConstructorCall): List<IrClass> {
    val listed = annotation.classReferenceArgument(Identifiers.Names.ARG_VIEWS)
    val nested = moduleClass.declarations
      .filterIsInstance<IrClass>()
      .filter { it.hasAnnotation(Identifiers.FqNames.EXPO_VIEW_ANNOTATION) }
    return (listed + nested).distinct()
  }
}
