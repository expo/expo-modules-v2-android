package io.github.expo.modules.v2.converters

/**
 * A growable `MutableList<Float>` over a `FloatArray`. Decoding a list of floats copies them in one
 * block, and each is boxed only when it is read, where an `ArrayList` boxes every element up front.
 */
internal class FloatArrayList(private var values: FloatArray) : AbstractMutableList<Float>(), RandomAccess {
  override var size: Int = values.size
    private set

  override fun get(index: Int): Float {
    checkIndex(index)
    return values[index]
  }

  override fun set(index: Int, element: Float): Float {
    checkIndex(index)
    val old = values[index]
    values[index] = element
    return old
  }

  override fun add(index: Int, element: Float) {
    if (index < 0 || index > size) {
      throw IndexOutOfBoundsException("Index: $index, size: $size")
    }
    if (size == values.size) {
      values = values.copyOf(maxOf(4, size * 2))
    }
    values.copyInto(values, index + 1, index, size)
    values[index] = element
    size++
    modCount++
  }

  override fun removeAt(index: Int): Float {
    checkIndex(index)
    val old = values[index]
    values.copyInto(values, index, index + 1, size)
    size--
    modCount++
    return old
  }

  private fun checkIndex(index: Int) {
    if (index < 0 || index >= size) {
      throw IndexOutOfBoundsException("Index: $index, size: $size")
    }
  }
}
