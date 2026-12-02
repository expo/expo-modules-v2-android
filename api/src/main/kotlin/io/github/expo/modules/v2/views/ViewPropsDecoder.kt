package io.github.expo.modules.v2.views

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.binary.newSharedView
import io.github.expo.modules.v2.types.AnyType
import io.github.expo.modules.v2.types.TypeCodesWriter
import io.github.expo.modules.v2.types.TypeDescriptor
import java.nio.BufferOverflowException

/** One prop of a view: the name JavaScript sets it by, and the type its value is encoded as. */
class ViewPropSpec(val name: String, val type: AnyType)

/**
 * PROTOTYPE. Describes the props of one view type, and turns their binary form into an immutable [P].
 *
 * What a `@ViewProps` class would generate; written by hand while the prototype settles the transport.
 * The native codec (`expo-modules-v2/views/ViewPropsCodec.h`) encodes each prop on the thread that
 * commits it, with the type from [props]. The view reads the props that changed when the UI thread
 * mounts them ([mount]), and this class decodes them with the same types' converters.
 *
 * One decoder serves every view of its type, so implementations must be stateless.
 */
@CalledFromNative(by = "expo-modules-v2/views/ViewPropsCodec.h")
abstract class ViewPropsDecoder<P : Any>(val props: List<ViewPropSpec>) {
  init {
    require(props.size <= MAX_PROPS) {
      "A view has at most $MAX_PROPS props; this one declares ${props.size}"
    }
    require(props.map { it.name }.toSet().size == props.size) { "Prop names must be unique" }
  }

  /** The props a view starts from. React sends only the props that are set. */
  abstract fun defaults(): P

  /**
   * Returns [props] with prop `indices[i]` set to `values[i]`. A null value resets the prop to its
   * value in [defaults]: React sends a removed prop as `null`.
   */
  protected abstract fun apply(props: P, indices: IntArray, values: Array<Any?>): P

  /** The index of the prop named [name], or -1. */
  fun indexOf(name: String): Int = props.indexOfFirst { it.name == name }

  /**
   * How each prop travels, by index: [INLINE_NONE] for props encoded in the binary format, otherwise
   * the kind of primitive that stays in the raw props React Native already hands Java (a string, a
   * number or a boolean), which the view manager reads from there.
   */
  val inlineKinds: IntArray = IntArray(props.size) { inlineKindOf(props[it].type) }

  /** The props of a view that React set none of. */
  fun initial(): MountedViewProps<P> = MountedViewProps(this, defaults(), LongArray(props.size), 0L)

  /**
   * Mounts one props update on top of [mounted], the props the view has (null for a new view): the
   * encoded props [handle] stands for (0 when the view has none), read through [reader], and the
   * first [inlineCount] inline props, read from the raw props, at [inlineIndices] with [inlineValues].
   * A null inline value resets the prop.
   *
   * Every commit sends the handle of the view's encoded props, changed or not. The handle the view
   * mounted last is skipped without asking native code: its props are the ones the view has.
   *
   * Returns null when there is nothing to do: no prop changed, or the handle no longer resolves and
   * the update has no inline props. A handle stops resolving when a later commit replaced its props;
   * that commit's mount item carries the newer handle.
   */
  fun mountUpdate(
    handle: Long,
    reader: EncodedViewPropsReader,
    inlineIndices: IntArray,
    inlineValues: Array<Any?>,
    inlineCount: Int,
    mounted: MountedViewProps<P>?
  ): PropsDiff<P>? {
    // Not `mounted?.handle`: comparing a `Long` with a `Long?` boxes both.
    val isNewHandle = handle != 0L && (mounted == null || handle != mounted.handle)
    val buf = if (isNewHandle) reader.readChanges(handle, mounted?.revisions) else null
    if (buf == null && inlineCount == 0) {
      return null
    }
    val encodedCount = buf?.getInt() ?: 0
    val count = encodedCount + inlineCount
    if (count == 0 && mounted != null) {
      return null
    }
    val indices = IntArray(count)
    val values = arrayOfNulls<Any?>(count)
    // Inline props have no revisions: the copy is only needed when an encoded prop changed.
    val revisions = when {
      mounted == null -> LongArray(props.size)
      encodedCount > 0 -> mounted.revisions.copyOf()
      else -> mounted.revisions
    }
    var changed = 0L
    for (i in 0 until encodedCount) {
      val index = buf!!.getInt()
      revisions[index] = buf.getLong()
      indices[i] = index
      values[i] = when (buf.getTag()) {
        ENTRY_VALUE -> props[index].type.anyConverter.readFromBuffer(buf)
        else -> null
      }
      changed = changed or (1L shl index)
    }
    for (j in 0 until inlineCount) {
      val index = inlineIndices[j]
      indices[encodedCount + j] = index
      values[encodedCount + j] = inlineValues[j]
      changed = changed or (1L shl index)
    }
    val base = mounted?.props ?: defaults()
    // A handle that no longer resolves was not mounted: the view keeps the one it had.
    val mountedHandle = if (buf != null) handle else mounted?.handle ?: 0L
    val new = MountedViewProps(this, apply(base, indices, values), revisions, mountedHandle)
    // The first props of a view are all new to it, set by React or not.
    return PropsDiff(mounted, new, if (mounted == null) allPropsMask() else changed)
  }

  internal fun allPropsMask(): Long =
    if (props.size == MAX_PROPS) -1L else (1L shl props.size) - 1

  /**
   * Writes the prop names and types into the shared bridge buffer, in the order native code indexes
   * them: `count: i32, count x { name: string, typeCodes: intArray, inline: u8 }`. Returns the
   * payload's length.
   */
  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/views/ViewPropsCodec.h")
  private fun encodeSpec(): Int {
    val buf = BinaryBuffer.newSharedView()
    val codes = TypeCodesWriter()
    try {
      buf.putInt(props.size)
      for (prop in props) {
        buf.putString(prop.name)
        codes.reset()
        prop.type.writeTypeCodes(codes)
        codes.writeTo(buf)
        buf.putTag(if (inlineKindOf(prop.type) == INLINE_NONE) 0 else 1)
      }
    } catch (overflow: BufferOverflowException) {
      throw IllegalArgumentException("The view's props do not fit in the bridge buffer", overflow)
    }
    return buf.position
  }

  companion object {
    /** One bit for each prop in the 64-bit sets [PropsDiff.changedProps] holds. */
    const val MAX_PROPS = 64

    /** The kinds of [inlineKinds]. */
    const val INLINE_NONE = 0
    const val INLINE_STRING = 1
    const val INLINE_DOUBLE = 2
    const val INLINE_FLOAT = 3
    const val INLINE_INT = 4
    const val INLINE_BOOLEAN = 5

    /**
     * Strings, numbers and booleans stay in the raw props: React Native hands Java those already, so
     * reading them there costs less than encoding them and fetching the bytes over JNI.
     */
    private fun inlineKindOf(type: AnyType): Int {
      val descriptor = type.descriptor as? TypeDescriptor.Simple ?: return INLINE_NONE
      return when (descriptor.javaClass) {
        String::class.java -> INLINE_STRING
        Double::class.javaObjectType, Double::class.javaPrimitiveType -> INLINE_DOUBLE
        Float::class.javaObjectType, Float::class.javaPrimitiveType -> INLINE_FLOAT
        Int::class.javaObjectType, Int::class.javaPrimitiveType -> INLINE_INT
        Boolean::class.javaObjectType, Boolean::class.javaPrimitiveType -> INLINE_BOOLEAN
        else -> INLINE_NONE
      }
    }

    /** Entry tags of the payload, as `EncodedViewProps::kEntryValue`/`kEntryReset` write them. */
    const val ENTRY_VALUE = 1
    const val ENTRY_RESET = 0
  }
}

/**
 * PROTOTYPE. The props a view has mounted, and the revision in which each last changed (0 for a prop
 * React never set). The revisions are what the view hands native code at the next mount, which then
 * writes only the props whose revision differs - so a commit that never mounted can't lose a change.
 */
class MountedViewProps<P : Any> internal constructor(
  val decoder: ViewPropsDecoder<P>,
  val props: P,
  internal val revisions: LongArray,
  /** The handle of the encoded props mounted last, or 0. A later commit that sends it again is skipped. */
  internal val handle: Long,
)

/** PROTOTYPE. What a view gets on each update: the props before and after, and what changed. */
class PropsDiff<P : Any>(
  val old: MountedViewProps<P>?,
  val new: MountedViewProps<P>,
  /** The changed props, one bit for each prop index. All props on a view's first update. */
  val changedProps: Long,
) {
  val isInitial: Boolean get() = old == null

  val newProps: P get() = new.props

  val oldProps: P? get() = old?.props

  fun changed(index: Int): Boolean = changedProps and (1L shl index) != 0L

  fun changed(name: String): Boolean {
    val index = new.decoder.indexOf(name)
    require(index >= 0) { "No prop named '$name'" }
    return changed(index)
  }

  /** The names of the changed props, in declaration order. */
  val changedNames: List<String>
    get() = new.decoder.props.filterIndexed { index, _ -> changed(index) }.map { it.name }
}
