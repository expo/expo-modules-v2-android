package io.github.expo.modules.v2.testapp

import io.github.expo.modules.v2.Event
import io.github.expo.modules.v2.ExpoModule
import io.github.expo.modules.v2.JS
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.Record
import io.github.expo.modules.v2.jsi.JavaScriptValue
import io.github.expo.modules.v2.testsupport.ExpoHermes
import io.github.expo.modules.v2.testsupport.HermesRuntime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Record
data class DynamicPoint(val x: Double, val label: String) : io.github.expo.modules.v2.records.Record

/**
 * Values of `Any`, `List<Any?>` and `Map<String, Any?>` that cross in a JNI slot: results, events,
 * promises and callback arguments. Native code decodes them through the bridge buffer when the
 * dynamic codec can carry them, and over JNI when it can't - a JSI handle, `Unit`, a class it has no
 * encoding for, or a value too large for the buffer. Either way JavaScript sees the same value.
 */
@ExpoModule(name = "Dynamic")
private class DynamicModule : Module() {
  @Event
  val onMap = event<Map<String, Any?>>()

  @JS
  fun everything(): Map<String, Any?> = mapOf(
    "int" to 7,
    "long" to (1L shl 53) + 2,
    "negZero" to -0.0,
    "nan" to Double.NaN,
    "inf" to Double.NEGATIVE_INFINITY,
    "float" to 1.5f,
    "bool" to true,
    "nothing" to null,
    "ascii" to "plain",
    "utf16" to "zażółć ⚡",
    "emoji" to "😀",
    "lone" to "a\uD800b",
    "nul" to "a\u0000b",
    "nested" to mapOf("list" to listOf(1, 2, 3), "deeper" to mapOf("k" to "v")),
    "mixed" to listOf(1, "two", null, 3.5, false, listOf<Any?>()),
    "doubles" to doubleArrayOf(0.5, -1.0),
    "ints" to intArrayOf(1, Int.MIN_VALUE),
    "bools" to booleanArrayOf(true, false),
    "bytes" to byteArrayOf(1, 2, -1),
    "zażółć" to "key",
    "point" to DynamicPoint(2.5, "p"),
  )

  @JS
  fun list(): List<Any?> = listOf(mapOf("id" to 1), mapOf("id" to 2), "three")

  @JS
  fun scalar(): Any? = "just a string"

  @JS
  fun nothing(): Any? = null

  /** A JSI handle inside the map: only a JNI slot can carry it. */
  @JS
  fun withHandle(value: JavaScriptValue): Map<String, Any?> = mapOf("handle" to value, "n" to 1)

  @JS
  fun withUnit(): Map<String, Any?> = mapOf("unit" to Unit, "n" to 1)

  /** A class neither codec converts: the error is the JNI decoder's, as before. */
  @JS
  fun unsupported(): Map<String, Any?> = mapOf("set" to setOf(1))

  /** More than the 256 KiB bridge buffer holds. */
  @JS
  fun huge(): Map<String, Any?> = (0 until 300).associate { "k$it" to "v".repeat(1024) + it }

  /** Emits while the call is running, then returns a map of its own. */
  @JS
  fun emitting(): Map<String, Any?> {
    onMap.emit(mapOf("during" to listOf(1, 2), "text" to "żółw"))
    return mapOf("after" to true)
  }

  @JS
  suspend fun later(): Map<String, Any?> = mapOf("async" to listOf("a", "b"), "n" to 3)

  @JS
  fun calling(callback: (Map<String, Any?>) -> Unit) {
    callback(mapOf("from" to "kotlin", "values" to listOf(1.5, 2.5)))
  }
}

/** Runs the JS thread until [script] stops evaluating to `null`, then returns it as a string. */
private fun HermesRuntime.awaitSettled(script: String): String {
  runEventLoop { !evaluate("($script) === null").getBool() }
  return evaluateAsString(script)
}

class DynamicResultTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  private fun withModule(block: (HermesRuntime) -> Unit) {
    HermesRuntime().use { runtime ->
      runtime.moduleRegistry.register(DynamicModule())
      runtime.evaluate("globalThis.D = expo.modules.Dynamic")
      block(runtime)
    }
  }

  @Test
  fun `a map of every kind of value arrives whole`() = withModule { runtime ->
    runtime.evaluate("globalThis.e = D.everything()")
    val checks = mapOf(
      "e.int === 7" to "true",
      "e.long === 9007199254740994" to "true",
      "Object.is(e.negZero, -0)" to "true",
      "Number.isNaN(e.nan)" to "true",
      "e.inf === -Infinity" to "true",
      "e.float === 1.5" to "true",
      "e.bool === true" to "true",
      "e.nothing === null && 'nothing' in e" to "true",
      "e.ascii" to "plain",
      "e.utf16" to "zażółć ⚡",
      "e.emoji === '\\uD83D\\uDE00'" to "true",
      "e.lone === 'a\\uD800b'" to "true",
      "e.nul === 'a\\u0000b'" to "true",
      "JSON.stringify(e.nested)" to """{"list":[1,2,3],"deeper":{"k":"v"}}""",
      "JSON.stringify(e.mixed)" to """[1,"two",null,3.5,false,[]]""",
      "JSON.stringify(e.doubles) + Array.isArray(e.doubles)" to "[0.5,-1]true",
      "JSON.stringify(e.ints)" to "[1,-2147483648]",
      "JSON.stringify(e.bools)" to "[true,false]",
      "e.bytes instanceof ArrayBuffer && new Int8Array(e.bytes).join()" to "1,2,-1",
      "e['zażółć']" to "key",
      "JSON.stringify(e.point)" to """{"x":2.5,"label":"p"}""",
      "Object.keys(e).length" to "21",
    )
    for ((expression, expected) in checks) {
      assertEquals(expected, runtime.evaluateAsString(expression), expression)
    }
  }

  @Test
  fun `lists, scalars and null in Any arrive as they are`() = withModule { runtime ->
    assertEquals("""[{"id":1},{"id":2},"three"]""", runtime.evaluateAsString("JSON.stringify(D.list())"))
    assertEquals("just a string", runtime.evaluateAsString("D.scalar()"))
    assertEquals("null", runtime.evaluateAsString("D.nothing()"))
  }

  @Test
  fun `a map holding a JSI handle or Unit falls back to JNI`() = withModule { runtime ->
    assertEquals(
      "true",
      runtime.evaluateAsString("const o = { tag: 1 }; const r = D.withHandle(o); r.handle === o && r.n === 1"),
    )
    assertEquals("true", runtime.evaluateAsString("const u = D.withUnit(); u.unit === undefined && u.n === 1"))
  }

  @Test
  fun `a value neither codec converts fails as it did over JNI`() = withModule { runtime ->
    val message = runtime.evaluateAsString("try { D.unsupported(); 'no error' } catch (e) { e.message }")
    assertTrue("unsupported class" in message, message)
  }

  @Test
  fun `a map larger than the buffer falls back to JNI`() = withModule { runtime ->
    assertEquals(
      "300 true",
      runtime.evaluateAsString(
        "const h = D.huge(); Object.keys(h).length + ' ' + (h.k299 === 'v'.repeat(1024) + '299')",
      ),
    )
  }

  @Test
  fun `an event emitted during a call and the call's result both arrive`() = withModule { runtime ->
    runtime.evaluate("globalThis.got = []; D.addListener('map', (m) => { got.push(m); });")
    assertEquals("""{"after":true}""", runtime.evaluateAsString("JSON.stringify(D.emitting())"))
    assertEquals("""[{"during":[1,2],"text":"żółw"}]""", runtime.evaluateAsString("JSON.stringify(got)"))
  }

  @Test
  fun `a promise and a callback get maps whole`() = withModule { runtime ->
    runtime.evaluate("globalThis.out = null; D.later().then((m) => { out = JSON.stringify(m); });")
    assertEquals("""{"async":["a","b"],"n":3}""", runtime.awaitSettled("globalThis.out"))
    assertEquals(
      """{"from":"kotlin","values":[1.5,2.5]}""",
      runtime.evaluateAsString("let c = null; D.calling((m) => { c = JSON.stringify(m); }); c"),
    )
  }
}
