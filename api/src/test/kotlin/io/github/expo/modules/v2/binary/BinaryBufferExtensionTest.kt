package io.github.expo.modules.v2.binary

import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.types.AnyType
import io.github.expo.modules.v2.types.CommonDescriptors
import io.github.expo.modules.v2.types.TypeDescriptor
import kotlin.test.Test
import kotlin.test.assertEquals

class BinaryBufferExtensionTest {
  private val buffer = BinaryBuffer.allocate(CAPACITY)

  private fun listType(element: TypeDescriptor.ObjectLike) =
    AnyType(TypeDescriptor.Parametrized(List::class.java, false, arrayOf(element)))

  /** Writes [value] as the list converter of [type] does, and rewinds for reading. */
  private fun written(type: AnyType, value: List<*>): BinaryBuffer {
    buffer.limit = CAPACITY
    buffer.position = 0
    type.anyConverter.writeToBuffer(buffer, value)
    buffer.limit = buffer.position
    buffer.position = 0
    return buffer
  }

  @Test
  fun `getShortString reads short ASCII, long and non-ASCII strings`() {
    for (value in listOf("", "a", "Card title 7", "x".repeat(64), "y".repeat(65), "żółć ⚡")) {
      buffer.position = 0
      buffer.putString(value)
      buffer.putInt(7)
      buffer.position = 0
      assertEquals(value, buffer.getShortString())
      assertEquals(7, buffer.getInt(), "after '$value'")
    }
  }

  @Test
  fun `getDoubleList reads what the list converter writes`() {
    val values = List(50) { it * 0.5 }
    val list = written(listType(CommonDescriptors.DOUBLE_BOXED), values).getDoubleList()
    assertEquals(values, list)
    assertEquals(buffer.limit, buffer.position)
    assertEquals(emptyList(), written(listType(CommonDescriptors.DOUBLE_BOXED), emptyList<Double>()).getDoubleList())
  }

  @Test
  fun `getStringList reads what the list converter writes`() {
    val values = List(10) { "tag$it" } + "żółć"
    val list = written(listType(CommonDescriptors.STRING), values).getStringList()
    assertEquals(values, list)
    assertEquals(buffer.limit, buffer.position)
  }

  private companion object {
    const val CAPACITY = 64 * 1024
  }
}
