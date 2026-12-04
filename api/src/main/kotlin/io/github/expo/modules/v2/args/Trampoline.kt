package io.github.expo.modules.v2.args

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.binary.BinaryValueCodec
import io.github.expo.modules.v2.binary.SlotOnlyValueException
import io.github.expo.modules.v2.binary.newSharedView
import io.github.expo.modules.v2.binary.rewind
import io.github.expo.modules.v2.converters.TypeConverter
import io.github.expo.modules.v2.types.TypeDescriptor
import io.github.expo.modules.v2.types.anyConverter
import java.nio.BufferOverflowException

@CalledFromNative(by = "expo-modules-v2/jni/JTrampoline.h")
object Trampoline {
  // MUST stay in sync with `config::kMaxFunctionArgs` in `expo-modules-v2/Config.h` and the
  // compiler plugin's `Identifiers.MAX_ARGUMENTS`.
  const val MAX_ARGUMENTS: Int = 8
  const val OVERFLOW_ARGUMENTS: Int = -1
  const val OVERFLOW_RESULT: Int = -1

  private val _overflowArguments = ThreadLocal.withInitial {
    object {
      val slots = arrayOfNulls<Any?>(MAX_ARGUMENTS)

      fun prepare(): Array<Any?> {
        slots.fill(null)
        return slots
      }
    }
  }

  private val overflowArguments
    get() = _overflowArguments.get()


  private val _overflowResult = ThreadLocal.withInitial {
    object {
      var value: Any? = null
    }
  }

  private var overflowResult
    get() = _overflowResult.get().value
    set(value) {
      _overflowResult.get().value = value
    }

  /** One thread's views of its bridge buffer: the arguments it reads, the result it writes, and more. */
  private class ThreadViews(val thread: Thread) {
    val arguments = BufferTrampolineArguments(BinaryBuffer.newSharedView())
    val result: BinaryBuffer = BinaryBuffer.newSharedView()

    /** For [readDynamic], apart from the other two. */
    val dynamic: BinaryBuffer = BinaryBuffer.newSharedView()
  }

  private val threadViews = ThreadLocal<ThreadViews>()

  /**
   * The views of the thread that called last. Every buffered call reads them, almost always on the
   * JS thread, and this check is much cheaper than a `ThreadLocal` lookup on ART, where `get` goes
   * through `WeakReference.get`.
   */
  @Volatile
  private var lastViews: ThreadViews? = null

  private fun views(): ThreadViews {
    val thread = Thread.currentThread()
    val cached = lastViews
    if (cached != null && cached.thread === thread) {
      return cached
    }
    val views = threadViews.get() ?: ThreadViews(thread).also { threadViews.set(it) }
    lastViews = views
    return views
  }

  private val argumentsView get() = views().arguments

  private val resultView get() = views().result.also { it.rewind() }


  @JvmStatic
  fun arguments(payloadLength: Int): TrampolineArguments {
    if (payloadLength == OVERFLOW_ARGUMENTS) {
      return OverflowTrampolineArguments(overflowArguments.slots)
    }

    return argumentsView.also { it.rewind(payloadLength) }
  }

  @JvmStatic
  @CalledFromNative(by = "expo-modules-v2/jni/JTrampoline.h")
  fun prepareOverflowArguments(): Array<Any?> = overflowArguments.prepare()

  @JvmStatic
  fun writeResult(value: Any?, type: TypeDescriptor): Int =
    writeResultTo(resultView, value, type)

  internal fun writeResultTo(buf: BinaryBuffer, value: Any?, type: TypeDescriptor): Int {
    val converter = type.anyConverter

    return try {
      converter.writeToBuffer(buf, value)
      buf.position
    } catch (_: BufferOverflowException) {
      overflow(converter, value)
    } catch (_: SlotOnlyValueException) {
      overflow(converter, value)
    }
  }

  private fun overflow(converter: TypeConverter<Any>, value: Any?): Int {
    overflowResult = if (converter.isPassthrough) {
      value
    } else {
      converter.toJni(value)
    }

    return OVERFLOW_RESULT
  }

  /**
   * Writes [value], a bridge value that crossed in a JNI slot, into the calling thread's buffer with
   * the dynamic codec, and returns its length; -1 when the codec cannot carry it (a JSI handle, `Unit`,
   * a class it has no encoding for) or it does not fit. Native code then decodes the whole value from
   * the buffer in one pass, where reading it over JNI costs several calls for every element.
   */
  @JvmStatic
  @CalledFromNative(by = "expo-modules-v2/jni/JTrampoline.h")
  fun writeDynamic(value: Any?): Int {
    val buf = resultView
    return try {
      BinaryValueCodec.writeDynamic(buf, value)
      buf.position
    } catch (_: RuntimeException) {
      // The JNI decoder takes over, and reports the value it cannot convert as it always did.
      -1
    }
  }

  /**
   * The value native code wrote at [offset] of the calling thread's buffer with the dynamic codec,
   * [length] bytes: an `Any`, `List` or `Map` argument that would otherwise be built over JNI an
   * element at a time. Native code may have written it after a call's own arguments, which this
   * leaves where they are.
   */
  @JvmStatic
  @CalledFromNative(by = "expo-modules-v2/jni/JTrampoline.h")
  fun readDynamic(offset: Int, length: Int): Any? {
    val buf = views().dynamic
    buf.limit = offset + length
    buf.position = offset
    return BinaryValueCodec.readDynamic(buf)
  }

  @JvmStatic
  @CalledFromNative(by = "expo-modules-v2/jni/JTrampoline.h")
  fun takeOverflowResult(): Any? {
    return overflowResult
  }
}
