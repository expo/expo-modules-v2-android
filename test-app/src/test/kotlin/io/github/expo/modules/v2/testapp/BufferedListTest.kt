package io.github.expo.modules.v2.testapp

import io.github.expo.modules.v2.ExpoModule
import io.github.expo.modules.v2.JS
import io.github.expo.modules.v2.Module
import io.github.expo.modules.v2.Record
import io.github.expo.modules.v2.moduleDefinitionOf
import io.github.expo.modules.v2.testsupport.ExpoHermes
import io.github.expo.modules.v2.testsupport.HermesRuntime
import kotlin.test.Test
import kotlin.test.assertEquals

@Record
private data class ListTag(val name: String) : io.github.expo.modules.v2.records.Record

/** Every kind of field the decoder picks on its own, some it does not, and records in records. */
@Record
private data class ListRow(
  val int: Int,
  val long: Long,
  val float: Float,
  val double: Double,
  val bool: Boolean,
  val text: String,
  val maybeInt: Int?,
  val maybeText: String?,
  val tag: ListTag,
  val maybeTag: ListTag?,
  val tags: List<ListTag?>,
) : io.github.expo.modules.v2.records.Record

private fun row(i: Int) = ListRow(
  int = i,
  long = 1L shl 40,
  float = 0.5f,
  double = 0.1,
  bool = i % 2 == 0,
  text = "zażółć $i",
  maybeInt = i.takeIf { it > 0 },
  maybeText = "x".takeIf { i == 0 },
  tag = ListTag("t$i"),
  maybeTag = ListTag("m").takeIf { i == 0 },
  tags = listOf(ListTag("a"), null),
)

@ExpoModule
private class Lists : Module() {
  @JS
  fun rows(count: Int): List<ListRow> = List(count) { row(it) }

  @JS
  fun gaps(): List<ListTag?> = listOf(null, ListTag("a"), null, ListTag("b"))

  @JS
  fun nothing(): List<ListTag?> = listOf(null, null)

  @JS
  fun nested(): List<List<ListTag>> = listOf(listOf(ListTag("a")), emptyList(), listOf(ListTag("b"), ListTag("c")))

  @JS
  fun ints(): List<Int?> = listOf(1, null, -1)

  @JS
  fun longs(): List<Long> = listOf(1L shl 40, -1L)

  @JS
  fun doubles(count: Int): List<Double> = List(count) { it + 0.5 }

  @JS
  fun bools(): List<Boolean> = listOf(true, false)

  @JS
  fun texts(): List<String?> = listOf("a", null, "", "ż")
}

/** Lists that come back through the buffer, and the values in them. */
class BufferedListTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
      registerDiscoveredTypes()
    }
  }

  private fun evaluate(script: String): String = HermesRuntime().use { runtime ->
    runtime.moduleRegistry.register(moduleDefinitionOf<Lists>(), Lists())
    runtime.evaluateAsString("const lists = expo.modules.Lists; $script")
  }

  @Test
  fun `records in a list keep every field`() {
    assertEquals(
      """[{"int":0,"long":1099511627776,"float":0.5,"double":0.1,"bool":true,"text":"zażółć 0",""" +
        """"maybeInt":null,"maybeText":"x","tag":{"name":"t0"},"maybeTag":{"name":"m"},"tags":[{"name":"a"},null]},""" +
        """{"int":1,"long":1099511627776,"float":0.5,"double":0.1,"bool":false,"text":"zażółć 1",""" +
        """"maybeInt":1,"maybeText":null,"tag":{"name":"t1"},"maybeTag":null,"tags":[{"name":"a"},null]}]""",
      evaluate("JSON.stringify(lists.rows(2))"),
    )
  }

  @Test
  fun `a list longer than one staged chunk keeps its order`() {
    assertEquals("true", evaluate("String(lists.rows(200).every((r, i) => r.int === i && r.tag.name === 't' + i))"))
    assertEquals("true", evaluate("String(lists.doubles(200).every((d, i) => d === i + 0.5))"))
  }

  @Test
  fun `nulls and empty lists of records stay in place`() {
    assertEquals("""[null,{"name":"a"},null,{"name":"b"}]""", evaluate("JSON.stringify(lists.gaps())"))
    assertEquals("[null,null]", evaluate("JSON.stringify(lists.nothing())"))
    assertEquals("[]", evaluate("JSON.stringify(lists.rows(0))"))
    assertEquals("""[[{"name":"a"}],[],[{"name":"b"},{"name":"c"}]]""", evaluate("JSON.stringify(lists.nested())"))
  }

  @Test
  fun `lists of primitives and strings keep their values`() {
    assertEquals(
      """[[1,null,-1],[1099511627776,-1],[0.5,1.5],[true,false],["a",null,"","ż"]]""",
      evaluate("JSON.stringify([lists.ints(), lists.longs(), lists.doubles(2), lists.bools(), lists.texts()])"),
    )
  }
}
