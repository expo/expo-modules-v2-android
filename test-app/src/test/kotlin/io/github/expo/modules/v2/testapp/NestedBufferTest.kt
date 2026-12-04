package io.github.expo.modules.v2.testapp

import io.github.expo.modules.v2.ExpoModule
import io.github.expo.modules.v2.JS
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.Record
import io.github.expo.modules.v2.testsupport.ExpoHermes
import io.github.expo.modules.v2.testsupport.HermesRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Record
data class NestedLabel(val text: String, val size: Double) : io.github.expo.modules.v2.records.Record

/**
 * A buffered argument is read from JavaScript while the call holds the thread's bridge buffer, so a
 * getter on it that calls another export runs while the buffer is taken: that inner call has to cross
 * without the buffer.
 */
@ExpoModule(name = "Nested")
private class NestedModule : Module() {
  @JS
  fun label(label: NestedLabel): String = "${label.text}:${label.size}"

  @JS
  fun upper(text: String): String = text.uppercase()

  @JS
  fun join(values: List<String>): String = values.joinToString("+")

  /** A buffered result. */
  @JS
  fun split(text: String): List<String> = text.split(",")
}

class NestedBufferTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  @Test
  fun `a getter that calls an export while a buffered argument is read`() {
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.register(NestedModule())
      runtime.evaluate("globalThis.N = expo.modules.Nested")
      assertEquals(
        "ABC:2.0",
        runtime.evaluateAsString("N.label({ get text() { return N.upper('abc'); }, size: 2 })"),
      )
      assertEquals(
        "X+y-z",
        runtime.evaluateAsString("N.join([{ toString() { return 'x'; } }.toString().toUpperCase(), N.join(['y', 'z']).replace('+', '-')])"),
      )
      assertEquals(
        "ABC:2.0|Q",
        runtime.evaluateAsString(
          "N.label({ get text() { return N.label({ get text() { return N.upper('abc'); }, size: 2 }) ? N.upper('abc') : ''; }, size: 2 }) + '|' + N.upper('q')",
        ),
      )
      // A buffered result would land on the arguments being encoded: the inner call fails instead,
      // and so does the outer one, with a JavaScript error.
      val message = runtime.evaluateAsString(
        "try { N.label({ get text() { return N.split('a,b').join(''); }, size: 1 }); 'no error' } catch (e) { e.message }",
      )
      assertTrue("bridge buffer" in message, message)
      // Both calls work again afterwards.
      assertEquals("a|b", runtime.evaluateAsString("N.split('a,b').join('|')"))
      assertEquals("X:1.0", runtime.evaluateAsString("N.label({ text: 'X', size: 1 })"))
    }
  }
}
