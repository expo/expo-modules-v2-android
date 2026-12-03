package io.github.expo.modules.v2.binary

import io.github.expo.kolibri.binary.BinaryBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class BinaryBufferExtensionTest {
  private val buffer = BinaryBuffer.allocate(CAPACITY)

  /** Writes [value] with kolibri's writer at [offset], then a sentinel int, and rewinds to [offset]. */
  private fun writtenString(value: String, offset: Int = 0): BinaryBuffer {
    buffer.limit = CAPACITY
    buffer.position = 0
    repeat(offset) { buffer.putTag(0x5A) }
    buffer.putString(value)
    buffer.putInt(SENTINEL)
    buffer.limit = buffer.position
    buffer.position = offset
    return buffer
  }

  private fun assertReadsBack(value: String, offset: Int = 0) {
    val expected = writtenString(value, offset).getString()
    assertEquals(value, expected, "kolibri round trip of a ${value.length}-unit string")
    val actual = writtenString(value, offset).readString()
    assertEquals(value, actual, "readString of a ${value.length}-unit string at offset $offset")
    assertEquals(SENTINEL, buffer.getInt(), "position after a ${value.length}-unit string")
  }

  @Test
  fun `readString reads ASCII of every length around the chunk and bulk boundaries`() {
    for (length in (0..300) + listOf(1023, 1024, 4095, 4096, 4097, 9000)) {
      assertReadsBack(String(CharArray(length) { (' '.code + (it * 7) % 95).toChar() }))
    }
  }

  @Test
  fun `readString reads UTF-16 of every length around the chunk and bulk boundaries`() {
    for (length in (1..300) + listOf(1024, 4096, 9000)) {
      assertReadsBack(String(CharArray(length) { if (it == 0) 'ż' else (0x20 + (it * 131) % 0xD000).toChar() }))
    }
  }

  @Test
  fun `readString keeps surrogate pairs, lone surrogates, NUL and Latin-1 as they are`() {
    val samples = listOf(
      "\uD83D\uDE00",
      "a\uD83D\uDE00b",
      "\uD83D\uDE00".repeat(70),
      "\uD800",
      "x\uDFFFy",
      "\uDC00\uD800",
      "\u0000",
      "a\u0000b\u0000",
      "\u0000".repeat(130),
      "café",
      "\u00FF\u0080",
      "\uFFFF\uFFFE",
      "żółć ⚡",
    )
    for (value in samples) {
      assertReadsBack(value)
    }
  }

  @Test
  fun `readString reads from unaligned positions`() {
    for (offset in 1..7) {
      assertReadsBack("Card title $offset", offset)
      assertReadsBack("x".repeat(200), offset)
      assertReadsBack("ż".repeat(37), offset)
    }
  }

  @Test
  fun `short primitive readers match kolibri's bulk readers bit for bit`() {
    for (count in 0..70) {
      val doubles = DoubleArray(count) {
        when (it % 5) {
          0 -> Double.NaN
          1 -> -0.0
          2 -> Double.MAX_VALUE
          3 -> Double.MIN_VALUE
          else -> it * -1.25
        }
      }
      val ints = IntArray(count) { if (it % 2 == 0) Int.MIN_VALUE + it else Int.MAX_VALUE - it }
      val longs = LongArray(count) { if (it % 2 == 0) Long.MIN_VALUE + it else (1L shl 53) + 1 + it }
      val floats = FloatArray(count) { if (it % 3 == 0) Float.NaN else if (it % 3 == 1) -0.0f else it / 3f }

      buffer.limit = CAPACITY
      buffer.position = 0
      buffer.putDoubles(doubles).putInts(ints).putLongs(longs).putFloats(floats).putInt(SENTINEL)
      buffer.position = 0

      assertContentEquals(doubles.map { it.toRawBits() }, buffer.readDoubles(count).map { it.toRawBits() })
      assertContentEquals(ints, buffer.readInts(count))
      assertContentEquals(longs, buffer.readLongs(count))
      assertContentEquals(floats.map { it.toRawBits() }, buffer.readFloats(count).map { it.toRawBits() })
      assertEquals(SENTINEL, buffer.getInt(), "position after $count of each")
    }
  }

  /** The bytes [write] puts into a fresh buffer, sentinel included, so positions are compared too. */
  private fun bytesOf(write: BinaryBuffer.() -> Unit): List<Byte> {
    val out = BinaryBuffer.allocate(CAPACITY)
    out.write()
    out.putInt(SENTINEL)
    val end = out.position
    out.position = 0
    return List(end) { out.getTag().toByte() }
  }

  @Test
  fun `writeString writes what putString writes`() {
    val samples = (0..300).flatMap { length ->
      listOf(
        String(CharArray(length) { (' '.code + (it * 7) % 95).toChar() }),
        String(CharArray(length) { if (it == length / 2) 'ż' else (0x20 + (it * 131) % 0xD000).toChar() }),
      )
    } + listOf(
      "\uD83D\uDE00", "a\uD83D\uDE00b", "\uD800", "x\uDFFFy", "\u0000", "a\u0000ż", "café", "\u00FF\u0080",
      "\uFFFF", "ż".repeat(4096), "x".repeat(4096) + "ż",
    )
    for (value in samples) {
      assertEquals(bytesOf { putString(value) }, bytesOf { writeString(value) }, "a ${value.length}-unit string")
      buffer.limit = CAPACITY
      buffer.position = 0
      buffer.writeString(value)
      buffer.position = 0
      assertEquals(value, buffer.readString())
    }
  }

  @Test
  fun `short primitive writers write what kolibri's bulk writers write`() {
    for (count in 0..70) {
      val doubles = DoubleArray(count) { if (it % 3 == 0) Double.NaN else if (it % 3 == 1) -0.0 else it * 1.5 }
      val ints = IntArray(count) { Int.MIN_VALUE + it * 7 }
      val longs = LongArray(count) { Long.MAX_VALUE - it }
      val floats = FloatArray(count) { if (it % 2 == 0) Float.NaN else -it / 7f }
      assertEquals(bytesOf { putDoubles(doubles) }, bytesOf { writeDoubles(doubles) }, "$count doubles")
      assertEquals(bytesOf { putInts(ints) }, bytesOf { writeInts(ints) }, "$count ints")
      assertEquals(bytesOf { putLongs(longs) }, bytesOf { writeLongs(longs) }, "$count longs")
      assertEquals(bytesOf { putFloats(floats) }, bytesOf { writeFloats(floats) }, "$count floats")
    }
  }

  private companion object {
    const val CAPACITY = 64 * 1024
    const val SENTINEL = 0x1234_5678
  }
}
