package io.github.expo.modules.v2.converters

import io.github.expo.modules.v2.types.CppType
import io.github.expo.kolibri.binary.BinaryBuffer
import java.util.UUID

/**
 * `java.util.UUID`, which crosses as its canonical string form: `8-4-4-4-12` hex digits, in either
 * case on the way in and lower case on the way out. Any other string is refused, so a union variant
 * of it hands such a string on to the next variant.
 */
class UuidConverter(
  isNullable: Boolean
) : TypeConverter<UUID>(isNullable) {
  override val kind: CppType get() = CppType.STRING

  override val isPassthrough: Boolean get() = false

  override fun fromJni(value: Any?): UUID? =
    handleNullable(value) { parseCanonicalUuid(it as String) }

  override fun toJni(value: UUID?): Any? =
    value?.toString()

  override fun writeToBuffer(buf: BinaryBuffer, value: UUID?) =
    buf.writePresent(value) { putString(it.toString()) }

  override fun readFromBuffer(buf: BinaryBuffer): UUID? =
    buf.readPresent { parseCanonicalUuid(getString()) }
}

/**
 * [value] as a UUID, only when it is in the canonical form. [UUID.fromString] is lenient: it takes
 * `1-2-3-4-5` and silently truncates over-long groups, so a string it accepts can come back as a
 * different one. Parsing here also reads the string once instead of twice.
 */
internal fun parseCanonicalUuid(value: String): UUID {
  var isCanonical = value.length == 36
  var most = 0L
  var least = 0L
  var i = 0
  while (isCanonical && i < 36) {
    if (i == 8 || i == 13 || i == 18 || i == 23) {
      isCanonical = value[i] == '-'
    } else {
      val digit = hexDigit(value[i])
      isCanonical = digit >= 0
      if (i < 18) {
        most = (most shl 4) or digit.toLong()
      } else {
        least = (least shl 4) or digit.toLong()
      }
    }
    i++
  }
  require(isCanonical) { "'$value' is not a UUID - expected 8-4-4-4-12 hexadecimal digits" }
  return UUID(most, least)
}

private fun hexDigit(c: Char): Int = when (c) {
  in '0'..'9' -> c - '0'
  in 'a'..'f' -> c - 'a' + 10
  in 'A'..'F' -> c - 'A' + 10
  else -> -1
}
