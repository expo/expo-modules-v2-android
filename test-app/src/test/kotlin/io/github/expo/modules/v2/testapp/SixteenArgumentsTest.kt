package io.github.expo.modules.v2.testapp

import io.github.expo.modules.v2.ExpoModule
import io.github.expo.modules.v2.JS
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.testsupport.ExpoHermes
import io.github.expo.modules.v2.testsupport.HermesRuntime
import kotlin.test.Test
import kotlin.test.assertEquals

@ExpoModule(name = "Sixteen")
private class SixteenModule : Module() {
  @JS
  fun ints(
    a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int,
    i: Int, j: Int, k: Int, l: Int, m: Int, n: Int, o: Int, p: Int,
  ): String = listOf(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p).joinToString(",")

  // Raw, buffered and object arguments mixed, the trailing ones optional.
  @JS
  fun mixed(
    a: String, b: Double, c: List<Int>, d: Boolean, e: Long, f: String, g: Map<String, Int>, h: Float,
    i: Int, j: String, k: Double, l: List<String>, m: Boolean, n: Int, o: String?, p: Int?,
  ): String = "$a|$b|$c|$d|$e|$f|$g|$h|$i|$j|$k|$l|$m|$n|$o|$p"

  @JS
  suspend fun async(
    a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int,
    i: Int, j: Int, k: Int, l: Int, m: Int, n: Int, o: Int, p: String,
  ): String = "${a + b + c + d + e + f + g + h + i + j + k + l + m + n + o}$p"
}

/** Functions of `Trampoline.MAX_ARGUMENTS` (16) arguments, called from JavaScript. */
class SixteenArgumentsTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  @Test
  fun `sixteen arguments arrive in order`() {
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.register(SixteenModule())
      assertEquals(
        (1..16).joinToString(","),
        runtime.evaluateAsString("expo.modules.Sixteen.ints(1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16)"),
      )
    }
  }

  @Test
  fun `sixteen arguments of mixed kinds arrive, and omitted optional ones are null`() {
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.register(SixteenModule())
      assertEquals(
        "a|1.5|[1, 2]|true|7|f|{x=1}|2.5|9|j|11.5|[l]|false|14|o|16",
        runtime.evaluateAsString(
          "expo.modules.Sixteen.mixed('a', 1.5, [1, 2], true, 7, 'f', {x: 1}, 2.5, 9, 'j', 11.5, ['l'], false, 14, 'o', 16)"
        ),
      )
      assertEquals(
        "a|1.5|[]|true|7|f|{}|2.5|9|j|11.5|[]|false|14|null|null",
        runtime.evaluateAsString(
          "expo.modules.Sixteen.mixed('a', 1.5, [], true, 7, 'f', {}, 2.5, 9, 'j', 11.5, [], false, 14)"
        ),
      )
    }
  }

  @Test
  fun `an async function takes sixteen arguments`() {
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.register(SixteenModule())
      runtime.evaluate(
        "globalThis.result = null; expo.modules.Sixteen.async(1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,'!').then(r => { globalThis.result = r })"
      )
      runtime.runEventLoop { !runtime.evaluate("globalThis.result === null").getBool() }
      assertEquals("120!", runtime.evaluateAsString("globalThis.result"))
    }
  }
}
