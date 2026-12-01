package io.github.expo.modules.v2.converters

/**
 * A growable `MutableList<Double>` over a `DoubleArray`. Decoding a list of doubles copies them in one
 * block, and each is boxed only when it is read, where an `ArrayList` boxes every element up front.
 */
internal class DoubleArrayList(private var values: DoubleArray) : AbstractMutableList<Double>(), RandomAccess {
  override var size: Int = values.size
    private set

  override fun get(index: Int): Double {
    checkIndex(index)
    return values[index]
  }

  override fun set(index: Int, element: Double): Double {
    checkIndex(index)
    val old = values[index]
    values[index] = element
    return old
  }

  override fun add(index: Int, element: Double) {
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

  override fun removeAt(index: Int): Double {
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
