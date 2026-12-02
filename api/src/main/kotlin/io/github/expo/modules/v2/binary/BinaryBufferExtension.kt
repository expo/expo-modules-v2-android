package io.github.expo.modules.v2.binary

import io.github.expo.kolibri.binary.BinaryBuffer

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

/** Strings up to this many ASCII characters are read by [getShortString] without JNI. */
private const val SHORT_STRING_CHARS = 64

/**
 * Reads a string as [BinaryBuffer.getString] does. A short ASCII string, the common case for props
 * and list items, is copied char by char and built from a `CharArray`: `getString` goes through a
 * `ThreadLocal` and a byte array that `String` decodes over JNI, which costs more than the copy for
 * a few dozen characters.
 */
fun BinaryBuffer.getShortString(): String {
  val start = position
  val prefix = getInt()
  if (prefix !in 0..SHORT_STRING_CHARS) {
    position = start
    return getString()
  }
  val chars = CharArray(prefix)
  for (i in 0 until prefix) {
    chars[i] = getTag().toChar()
  }
  return String(chars)
}
