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

  private val _argumentsView = ThreadLocal.withInitial {
    BufferTrampolineArguments(BinaryBuffer.newSharedView())
  }

  private val argumentsView get() = _argumentsView.get()

  private val _resultView = ThreadLocal.withInitial {
    BinaryBuffer.newSharedView()
  }

  private val resultView get() = _resultView.get().also { it.rewind() }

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

  @JvmStatic
  @CalledFromNative(by = "expo-modules-v2/jni/JTrampoline.h")
  fun takeOverflowResult(): Any? {
    return overflowResult
  }
}
