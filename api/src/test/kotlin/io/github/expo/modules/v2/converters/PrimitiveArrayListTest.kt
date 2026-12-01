package io.github.expo.modules.v2.converters

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PrimitiveArrayListTest {
  @Test
  fun `IntArrayList behaves as a growable list of ints`() {
    val list = IntArrayList(intArrayOf(1, 2))
    list.add(3)
    list.add(0, 0)
    list[1] = 5
    assertEquals(2, list.removeAt(2))
    repeat(10) { list.add(it) }

    val expected = listOf(0, 5, 3) + (0 until 10)
    assertEquals(expected, list)
    assertEquals(expected.hashCode(), list.hashCode())
    assertFailsWith<IndexOutOfBoundsException> { list[list.size] }
  }

  @Test
  fun `LongArrayList behaves as a growable list of longs`() {
    val list = LongArrayList(longArrayOf(1L, 2L))
    list.add(3L)
    list.add(0, Long.MAX_VALUE)
    list[1] = 5L
    assertEquals(2L, list.removeAt(2))
    repeat(10) { list.add(it.toLong()) }

    val expected = listOf(Long.MAX_VALUE, 5L, 3L) + (0L until 10L)
    assertEquals(expected, list)
    assertEquals(expected.hashCode(), list.hashCode())
    assertFailsWith<IndexOutOfBoundsException> { list.add(list.size + 1, 0L) }
  }

  @Test
  fun `FloatArrayList behaves as a growable list of floats`() {
    val list = FloatArrayList(floatArrayOf(1f, 2f))
    list.add(3f)
    list.add(0, 0.5f)
    list[1] = 1.5f
    assertEquals(2f, list.removeAt(2))
    repeat(10) { list.add(it.toFloat()) }

    val expected = listOf(0.5f, 1.5f, 3f) + (0 until 10).map { it.toFloat() }
    assertEquals(expected, list)
    assertEquals(expected.hashCode(), list.hashCode())
    assertFailsWith<IndexOutOfBoundsException> { list[-1] }
  }
}
