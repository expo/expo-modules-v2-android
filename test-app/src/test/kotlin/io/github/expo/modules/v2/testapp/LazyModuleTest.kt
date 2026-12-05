package io.github.expo.modules.v2.testapp

import io.github.expo.modules.v2.ExpoModule
import io.github.expo.modules.v2.JS
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.module
import io.github.expo.modules.v2.testsupport.ExpoHermes
import io.github.expo.modules.v2.testsupport.HermesRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

@ExpoModule(name = "Lazy")
private class LazyModule : Module() {
  var destroyed = 0

  @JS
  fun answer(): Int = 42

  override fun onDestroy() {
    destroyed++
  }
}

/** `ModuleRegistry.registerLazily`: the module is made on first use, once, and only then destroyed. */
class LazyModuleTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  @Test
  fun `a lazily registered module is created when JavaScript first reads it`() {
    var created = 0
    lateinit var module: LazyModule
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.registerLazily("Lazy", LazyModule::class.java) {
        created++
        LazyModule().also { module = it }
      }
      assertEquals(0, created)
      assertEquals(42, runtime.evaluate("expo.modules.Lazy.answer()").getInt())
      assertEquals(42, runtime.evaluate("expo.modules.Lazy.answer()").getInt())
      assertEquals(1, created)
      assertSame(module, runtime.context.module<LazyModule>())
    }
    assertEquals(1, module.destroyed)
  }

  @Test
  fun `a lazily registered module is created by a lookup from Kotlin, and never when unused`() {
    var created = 0
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.registerLazily("Lazy", LazyModule::class.java) { created++; LazyModule() }
      runtime.moduleRegistry.registerLazily("Unused", LazyModule::class.java) { error("never made") }
      val module = runtime.context.module<LazyModule>()
      assertEquals(1, created)
      assertEquals(42, module!!.answer())
    }
  }
}
