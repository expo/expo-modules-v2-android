package io.github.expo.modules.v2.modules

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.ExpoContext
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.binary.ModuleDescriptorEncoder
import io.github.expo.modules.v2.binary.newSharedView
import io.github.expo.modules.v2.core.ExpoModulesV2
import io.github.expo.modules.v2.views.ModuleView
import io.github.expo.modules.v2.views.ViewType
import java.nio.BufferOverflowException

@CalledFromNative(by = "expo-modules-v2/jni/JModuleRegistry.h")
class ModuleRegistry internal constructor(private val context: ExpoContext) {
  private inner class Entry(
    /** The module's class, known before a lazily registered module exists. */
    val type: Class<out Module>,
    private var factory: (() -> Module)?,
    created: Module?,
    definition: ModuleBuilder?
  ) {
    @Volatile
    private var instance: Module? = created

    /** The module, created on first use when it was registered lazily. */
    val module: Module
      get() {
        instance?.let { return it }
        synchronized(this) {
          instance?.let { return it }
          val created = checkNotNull(factory).invoke()
          check(type.isInstance(created)) { "The factory of ${type.name} made a ${created.javaClass.name}" }
          created.bindContext(context)
          factory = null
          instance = created
          return created
        }
      }

    /** The module when it exists already. */
    val moduleIfCreated: Module?
      get() = instance

    lateinit var functions: List<ModuleFunctionDefinition>
      private set
    lateinit var properties: List<ModulePropertyDefinition>
      private set
    lateinit var sharedClasses: List<ModuleSharedClassDefinition>
      private set
    lateinit var events: List<ModuleEventDefinition>
      private set

    init {
      definition?.let(::adopt)
    }

    /** The module's views, listed without defining the module. */
    val views: List<ViewType> by lazy { module.`views$ExpoModulesV2`() }

    /** Defines the module, registered as [name], unless it already is. */
    fun define(name: String) {
      synchronized(this) {
        if (::functions.isInitialized) {
          return
        }

        val builder = ModuleBuilder()
        val defined = module.`define$ExpoModulesV2`(builder)
        check(defined == name) {
          "${module.javaClass.name} reported the name '$name' but defined itself as '$defined'"
        }
        adopt(builder)
      }
    }

    private fun adopt(definition: ModuleBuilder) {
      properties = definition.properties
      sharedClasses = definition.sharedClasses
      events = definition.events
      functions = definition.functions
    }
  }

  /** Guarded by itself: the context reads it from any thread, and JavaScript from the JS thread. */
  private val modules = LinkedHashMap<String, Entry>()

  fun register(name: String, module: Module, build: ModuleBuilder.() -> Unit) {
    add(name, module, ModuleBuilder().apply(build))
  }

  /**
   * Registers a module that declares its exports with [io.github.expo.modules.v2.JS]. The name and
   * every export come from the definition the compiler plugin generated on [module].
   *
   * @return the name of the module, under which JavaScript reaches it in `expo.modules`.
   */
  fun register(module: Module): String {
    module.`name$ExpoModulesV2`()?.let { name ->
      add(name, module, definition = null)
      return name
    }

    val builder = ModuleBuilder()
    val name = requireNotNull(module.`define$ExpoModulesV2`(builder)) {
      "${module.javaClass.name} is not annotated with @JS, so it declares no exports - annotate it, " +
        "or register it with register(name, module) { ... }"
    }
    add(name, module, builder)
    return name
  }

  /**
   * The views of every registered module, in the order the modules were registered, under the names
   * React Native knows them by. The host registers each one with React Native before the first
   * surface starts.
   */
  fun views(): List<ModuleView> {
    val entries = synchronized(modules) { modules.entries.map { it.key to it.value } }
    return entries.flatMap { (name, entry) -> moduleViews(name, entry.views) }
  }

  /**
   * Registers a module that declares its exports with [io.github.expo.modules.v2.JS], without
   * creating it: [factory] runs when JavaScript first reads `expo.modules[name]` or Kotlin first looks
   * the module up by its class - the way React Native creates its TurboModules. [name] must be the
   * name the module's `@ExpoModule` declares.
   */
  fun <T : Module> registerLazily(name: String, type: Class<T>, factory: () -> T) {
    synchronized(modules) {
      require(name !in modules) { "Module '$name' is already registered" }
      modules[name] = Entry(type, factory, created = null, definition = null)
    }
  }

  /** Every registered module that exists, in the order they were registered. */
  internal fun modules(): List<Module> = synchronized(modules) { modules.values.mapNotNull { it.moduleIfCreated } }

  /** The registered module of [type], created if it was registered lazily, or null when there is none. */
  internal fun <T : Module> module(type: Class<T>): T? {
    val entry = synchronized(modules) { modules.values.firstOrNull { type.isAssignableFrom(it.type) } }
    return entry?.module?.let(type::cast)
  }

  private fun add(name: String, module: Module, definition: ModuleBuilder?) {
    synchronized(modules) {
      require(name !in modules) { "Module '$name' is already registered" }

      module.bindContext(context)
      modules[name] = Entry(module.javaClass, factory = null, created = module, definition = definition)
    }
  }

  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/jni/JModuleRegistry.h")
  private fun encodeModule(name: String): Any? {
    val entry = synchronized(modules) { modules[name] } ?: return null
    entry.define(name)
    try {
      ModuleDescriptorEncoder.encode(
        BinaryBuffer.newSharedView(),
        entry.functions,
        entry.properties,
        entry.sharedClasses,
        entry.events,
        moduleViews(name, entry.views),
      )
    } catch (overflow: BufferOverflowException) {
      throw IllegalArgumentException(
        "Module '$name' registration metadata does not fit in the fixed bridge buffer",
        overflow,
      )
    }
    return entry.module
  }

  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/jni/JModuleRegistry.h")
  private fun encodeModuleNames(): Int {
    val buf = BinaryBuffer.newSharedView()

    try {
      buf.putStringCollection(synchronized(modules) { modules.keys.toList() })
    } catch (overflow: BufferOverflowException) {
      throw IllegalArgumentException(
        "The registered module names do not fit in the fixed bridge buffer",
        overflow,
      )
    }

    return buf.position
  }

  companion object {
    init {
      ExpoModulesV2.load()
    }

    /** The views of the module [name]: each under its own name, and the first as the default view too. */
    internal fun moduleViews(name: String, views: List<ViewType>): List<ModuleView> {
      if (views.isEmpty()) {
        return emptyList()
      }
      val names = views.map { it.jsName }
      require(names.size == names.toSet().size) {
        "Module '$name' has more than one view named ${names.groupBy { it }.filterValues { it.size > 1 }.keys}"
      }
      return listOf(ModuleView(name, views.first(), isDefault = true)) +
        views.map { ModuleView(name, it, isDefault = false) }
    }
  }
}
