package io.github.expo.modules.v2.testapp

import io.github.expo.modules.v2.ExpoModule
import io.github.expo.modules.v2.JS
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.testsupport.ExpoHermes
import io.github.expo.modules.v2.testsupport.HermesRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [value] with the class of every leaf, so a test sees what Kotlin got, not just its text. */
private fun describe(value: Any?): String = when (value) {
  null -> "null"
  is Map<*, *> -> value.entries.sortedBy { it.key as String }
    .joinToString(", ", "${value.javaClass.simpleName}{", "}") { "${it.key}=${describe(it.value)}" }
  is List<*> -> value.joinToString(", ", "${value.javaClass.simpleName}[", "]") { describe(it) }
  is ByteArray -> "ByteArray(${value.joinToString(",")})"
  else -> "${value.javaClass.simpleName}($value)"
}

/**
 * Arguments of type `Any`, `List<Any?>` and `Map<String, Any?>`, which cross in a JNI slot. Native
 * code encodes an array or plain object for them through the bridge buffer and Kotlin reads it back
 * in one call; Kotlin gets the same values, and JavaScript the same errors, as over JNI.
 */
@ExpoModule(name = "DynamicArgs")
private class DynamicArgsModule : Module() {
  @JS
  fun any(value: Any?): String = describe(value)

  @JS
  fun map(value: Map<String, Any?>): String = describe(value)

  @JS
  fun list(value: List<Any?>): String = describe(value)

  /** A buffered argument before the dynamic one: the dynamic one is written after it. */
  @JS
  fun tagged(id: String, options: Map<String, Any?>, after: String): String =
    "$id|${describe(options)}|$after"

  /** Elements that aren't `Any?` themselves: each map crosses on its own. */
  @JS
  fun rows(rows: List<Map<String, Any?>>): String = describe(rows)

  /** Non-null values, which the codec can't promise: always over JNI. */
  @JS
  fun strict(value: Map<String, Any>): String = describe(value)

  @JS
  fun upper(text: String): String = text.uppercase()

  @JS
  fun size(value: Map<String, Any?>): Int = value.size
}

class DynamicArgumentTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  private fun withModule(block: (HermesRuntime) -> Unit) {
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.register(DynamicArgsModule())
      runtime.evaluate("globalThis.A = expo.modules.DynamicArgs")
      block(runtime)
    }
  }

  @Test
  fun `every kind of value arrives with the types the JNI encoder gives`() = withModule { runtime ->
    assertEquals(
      "HashMap{arr=ArrayList[Double(1.0), Double(2.5)], bool=Boolean(true), buf=ByteArray(1,2), " +
        "emoji=String(😀), lone=String(a\uD800b), mixed=ArrayList[Double(1.0), String(x), null, " +
        "Boolean(false), HashMap{}], n=Double(-0.0), nested=HashMap{deep=HashMap{k=String(v)}}, " +
        "nothing=null, nul=String(a\u0000b), s=String(zażółć), undef=null}",
      runtime.evaluateAsString(
        "A.map({ n: -0, bool: true, s: 'zażółć', emoji: '\\uD83D\\uDE00', lone: 'a\\uD800b', nul: 'a\\u0000b', " +
          "nothing: null, undef: undefined, arr: [1, 2.5], mixed: [1, 'x', null, false, {}], " +
          "nested: { deep: { k: 'v' } }, buf: new Uint8Array([1, 2]).buffer })",
      ),
    )
    assertEquals("ArrayList[Double(1.0), HashMap{a=ArrayList[]}]", runtime.evaluateAsString("A.list([1, { a: [] }])"))
    assertEquals("HashMap{x=Double(1.0)}", runtime.evaluateAsString("A.any({ x: 1 })"))
    assertEquals("ArrayList[String(a)]", runtime.evaluateAsString("A.any(['a'])"))
    assertEquals("String(plain)", runtime.evaluateAsString("A.any('plain')"))
    assertEquals("null", runtime.evaluateAsString("A.any(undefined)"))
  }

  @Test
  fun `values the codec does not take arrive as the JNI encoder builds them`() = withModule { runtime ->
    // A typed array is no array to either encoder: a map of its indices.
    assertEquals("HashMap{0=Double(7.0), 1=Double(8.0)}", runtime.evaluateAsString("A.any(new Uint8Array([7, 8]))"))
    // An array given for a map: the map encoder reads its indices; the codec would make a list.
    assertEquals("HashMap{0=Double(1.0), 1=Double(2.0)}", runtime.evaluateAsString("A.map([1, 2])"))
    assertEquals("HashMap{a=Double(1.0)}", runtime.evaluateAsString("A.strict({ a: 1 })"))
    assertEquals(
      "ArrayList[HashMap{id=Double(1.0)}, HashMap{id=Double(2.0)}]",
      runtime.evaluateAsString("A.rows([{ id: 1 }, { id: 2 }])"),
    )
  }

  @Test
  fun `errors are the JNI encoder's`() = withModule { runtime ->
    fun error(call: String) = runtime.evaluateAsString("try { $call; 'no error' } catch (e) { e.message }")
    assertTrue("Cannot convert a JS function" in error("A.map({ f() {} })"), error("A.map({ f() {} })"))
    assertTrue("Cannot convert this JS value" in error("A.map({ b: 10n })"), error("A.map({ b: 10n })"))
    assertTrue("no error" != error("A.list({ a: 1 })"))
  }

  @Test
  fun `a buffered argument next to a dynamic one keeps its bytes`() = withModule { runtime ->
    assertEquals(
      "first|HashMap{k=ArrayList[String(v)]}|last",
      runtime.evaluateAsString("A.tagged('first', { k: ['v'] }, 'last')"),
    )
  }

  @Test
  fun `a value larger than the buffer crosses over JNI`() = withModule { runtime ->
    assertEquals(
      "300",
      runtime.evaluateAsString(
        "const big = {}; for (let i = 0; i < 300; i++) big['k' + i] = 'v'.repeat(1024); A.size(big)",
      ),
    )
  }

  @Test
  fun `a getter that calls an export while the value is encoded`() = withModule { runtime ->
    assertEquals(
      "HashMap{a=String(UP)}",
      runtime.evaluateAsString("A.map({ get a() { return A.upper('up'); } })"),
    )
    assertEquals(
      "id|HashMap{a=String(UP)}|end",
      runtime.evaluateAsString("A.tagged('id', { get a() { return A.upper('up'); } }, 'end')"),
    )
  }
}
