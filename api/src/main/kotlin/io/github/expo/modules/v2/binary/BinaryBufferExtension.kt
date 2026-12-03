package io.github.expo.modules.v2.binary

import io.github.expo.kolibri.binary.BinaryBuffer
import java.nio.ByteOrder

internal fun BinaryBuffer.Companion.newSharedView(limit: Int = -1) =
  BinaryBuffer
    .shared()
    .duplicateView()
    .also {
      if (limit > 0) {
        it.limit = limit
      }
    }

internal fun BinaryBuffer.rewind(limit: Int = -1) = apply {
  position = 0
  if (limit > 0) {
    this.limit = limit
  }
}

/**
 * Strings shorter than this many UTF-16 units are read eight bytes at a time by [readString]; longer
 * ones in one bulk copy. Measured on ART (Cortex-A76 and A55), where both cross over between 64 and
 * 256 units.
 */
private const val SHORT_STRING_UNITS = 128

/**
 * Primitive arrays shorter than this are read element by element by [readDoubles] and friends;
 * longer ones through kolibri's bulk copy. Measured on ART, where they cross over at about 32.
 */
private const val SHORT_PRIMITIVE_ARRAY = 32

/**
 * Strings with a non-ASCII character are written four units at a time by [writeString] below this
 * many units. On a Cortex-A55 `putString` catches up at about 110.
 */
private const val SHORT_UTF16_WRITE_UNITS = 96

/** Whether a `long` read from the (native order) buffer holds its first byte lowest. */
private val LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

/**
 * Reads a string as [BinaryBuffer.getString] does, without its fixed cost on ART.
 *
 * `getString` copies every string out through a `ThreadLocal` scratch array, a JNI copy
 * (`Memory.peekByteArray`) and, for ASCII, a JNI decode (`isoLatin1BytesToChars`) into a second,
 * temporary `char[]`: about 550 ns on a Cortex-A76 and 2.3 us on an A55 before the first character.
 * HotSpot intrinsifies all of it, so it never showed on the desktop.
 *
 * Here, a string shorter than [SHORT_STRING_UNITS] is read with `getLong`, which ART compiles to a
 * plain load, and widened into the `CharArray` the `String` is built from. A longer ASCII string is
 * one bulk copy into a `ByteArray` and the `String(ascii, hibyte = 0, ...)` constructor, which builds
 * the Latin-1 string from it in one step on both runtimes. A longer UTF-16 string goes through
 * `getString`, whose bulk copy wins at that length.
 */
fun BinaryBuffer.readString(): String {
  if (!LITTLE_ENDIAN) {
    return getString()
  }
  val prefix = getInt()
  if (prefix >= 0) {
    return if (prefix < SHORT_STRING_UNITS) readShortAscii(prefix) else readLongAscii(prefix)
  }
  val units = -prefix
  if (units < SHORT_STRING_UNITS) {
    return readShortUtf16(units)
  }
  position -= Int.SIZE_BYTES
  return getString()
}

private fun BinaryBuffer.readShortAscii(length: Int): String {
  val chars = CharArray(length)
  var i = 0
  while (i + Long.SIZE_BYTES <= length) {
    val word = getLong()
    chars[i] = (word and 0xFF).toInt().toChar()
    chars[i + 1] = ((word ushr 8) and 0xFF).toInt().toChar()
    chars[i + 2] = ((word ushr 16) and 0xFF).toInt().toChar()
    chars[i + 3] = ((word ushr 24) and 0xFF).toInt().toChar()
    chars[i + 4] = ((word ushr 32) and 0xFF).toInt().toChar()
    chars[i + 5] = ((word ushr 40) and 0xFF).toInt().toChar()
    chars[i + 6] = ((word ushr 48) and 0xFF).toInt().toChar()
    chars[i + 7] = (word ushr 56).toInt().toChar()
    i += Long.SIZE_BYTES
  }
  while (i < length) {
    chars[i++] = getTag().toChar()
  }
  return String(chars)
}

@Suppress("DEPRECATION", "PLATFORM_CLASS_MAPPED_TO_KOTLIN")
private fun BinaryBuffer.readLongAscii(length: Int): String =
  java.lang.String(getBytes(length), 0, 0, length) as String

private fun BinaryBuffer.readShortUtf16(units: Int): String {
  val chars = CharArray(units)
  var i = 0
  while (i + 4 <= units) {
    val word = getLong()
    chars[i] = (word and 0xFFFF).toInt().toChar()
    chars[i + 1] = ((word ushr 16) and 0xFFFF).toInt().toChar()
    chars[i + 2] = ((word ushr 32) and 0xFFFF).toInt().toChar()
    chars[i + 3] = (word ushr 48).toInt().toChar()
    i += 4
  }
  while (i < units) {
    chars[i++] = (getTag() or (getTag() shl 8)).toChar()
  }
  return String(chars)
}

/**
 * [count] doubles, as [BinaryBuffer.getDoubles] reads them. A short run is read one by one: the bulk
 * copy allocates a `DoubleBuffer` view and crosses JNI on ART, which costs more than ~32 reads.
 */
fun BinaryBuffer.readDoubles(count: Int): DoubleArray =
  if (count < SHORT_PRIMITIVE_ARRAY) DoubleArray(count) { getDouble() } else getDoubles(count)

/** [count] ints, as [BinaryBuffer.getInts] reads them; see [readDoubles]. */
fun BinaryBuffer.readInts(count: Int): IntArray =
  if (count < SHORT_PRIMITIVE_ARRAY) IntArray(count) { getInt() } else getInts(count)

/** [count] longs, as [BinaryBuffer.getLongs] reads them; see [readDoubles]. */
fun BinaryBuffer.readLongs(count: Int): LongArray =
  if (count < SHORT_PRIMITIVE_ARRAY) LongArray(count) { getLong() } else getLongs(count)

/** [count] floats, as [BinaryBuffer.getFloats] reads them; see [readDoubles]. */
fun BinaryBuffer.readFloats(count: Int): FloatArray =
  if (count < SHORT_PRIMITIVE_ARRAY) FloatArray(count) { getFloat() } else getFloats(count)

/**
 * Writes a string as [BinaryBuffer.putString] does. A string of [SHORT_STRING_UNITS] units or more
 * goes through `putString`. A shorter one is written eight ASCII characters at a time with `putLong`,
 * as `putString` writes ASCII too, and starts over as UTF-16 at its first other character: four
 * units at a time when shorter than [SHORT_UTF16_WRITE_UNITS], where `putString` would copy it
 * through a `ThreadLocal` scratch array and a `CharBuffer` view whose bulk put crosses JNI on ART.
 */
fun BinaryBuffer.writeString(value: String) {
  val length = value.length
  if (length >= SHORT_STRING_UNITS || !LITTLE_ENDIAN) {
    putString(value)
    return
  }
  val start = position
  if (!tryWriteShortAscii(value, length)) {
    position = start
    if (length < SHORT_UTF16_WRITE_UNITS) {
      writeShortUtf16(value, length)
    } else {
      putString(value)
    }
  }
}

private fun BinaryBuffer.tryWriteShortAscii(value: String, length: Int): Boolean {
  putInt(length)
  var i = 0
  while (i + Long.SIZE_BYTES <= length) {
    val c0 = value[i].code
    val c1 = value[i + 1].code
    val c2 = value[i + 2].code
    val c3 = value[i + 3].code
    val c4 = value[i + 4].code
    val c5 = value[i + 5].code
    val c6 = value[i + 6].code
    val c7 = value[i + 7].code
    if ((c0 or c1 or c2 or c3 or c4 or c5 or c6 or c7) >= 0x80) {
      return false
    }
    putLong(
      c0.toLong() or
        (c1.toLong() shl 8) or
        (c2.toLong() shl 16) or
        (c3.toLong() shl 24) or
        (c4.toLong() shl 32) or
        (c5.toLong() shl 40) or
        (c6.toLong() shl 48) or
        (c7.toLong() shl 56),
    )
    i += Long.SIZE_BYTES
  }
  while (i < length) {
    val c = value[i].code
    if (c >= 0x80) {
      return false
    }
    putTag(c)
    i++
  }
  return true
}

private fun BinaryBuffer.writeShortUtf16(value: String, length: Int) {
  putInt(-length)
  var i = 0
  while (i + 4 <= length) {
    putLong(
      value[i].code.toLong() or
        (value[i + 1].code.toLong() shl 16) or
        (value[i + 2].code.toLong() shl 32) or
        (value[i + 3].code.toLong() shl 48),
    )
    i += 4
  }
  while (i < length) {
    val unit = value[i].code
    putTag(unit and 0xFF)
    putTag(unit ushr 8)
    i++
  }
}

/** Writes [values] as [BinaryBuffer.putDoubles] does; a short run one by one, see [readDoubles]. */
fun BinaryBuffer.writeDoubles(values: DoubleArray) {
  if (values.size < SHORT_PRIMITIVE_ARRAY) {
    for (value in values) putDouble(value)
  } else {
    putDoubles(values)
  }
}

/** Writes [values] as [BinaryBuffer.putInts] does; see [writeDoubles]. */
fun BinaryBuffer.writeInts(values: IntArray) {
  if (values.size < SHORT_PRIMITIVE_ARRAY) {
    for (value in values) putInt(value)
  } else {
    putInts(values)
  }
}

/** Writes [values] as [BinaryBuffer.putLongs] does; see [writeDoubles]. */
fun BinaryBuffer.writeLongs(values: LongArray) {
  if (values.size < SHORT_PRIMITIVE_ARRAY) {
    for (value in values) putLong(value)
  } else {
    putLongs(values)
  }
}

/** Writes [values] as [BinaryBuffer.putFloats] does; see [writeDoubles]. */
fun BinaryBuffer.writeFloats(values: FloatArray) {
  if (values.size < SHORT_PRIMITIVE_ARRAY) {
    for (value in values) putFloat(value)
  } else {
    putFloats(values)
  }
}
