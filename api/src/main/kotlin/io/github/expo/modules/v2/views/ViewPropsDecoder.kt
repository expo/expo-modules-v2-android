package io.github.expo.modules.v2.views

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.binary.getDoubleList
import io.github.expo.modules.v2.binary.getStringList
import io.github.expo.modules.v2.binary.newSharedView
import io.github.expo.modules.v2.binary.rewind
import io.github.expo.modules.v2.types.AnyType
import io.github.expo.modules.v2.types.TypeCodesWriter
import java.nio.BufferOverflowException

/** One prop of a view: the name JavaScript sets it by, and the type its value is encoded as. */
class ViewPropSpec(val name: String, val type: AnyType)

/**
 * PROTOTYPE. Describes the props of one view type, and builds its immutable props objects [P].
 *
 * What a `@ViewProps` class would generate; written by hand while the prototype settles the transport.
 * The native codec (`expo-modules-v2/views/ViewPropsCodec.h`) encodes the props each commit sets, with
 * the types from [props], and calls [stageEncoded] on the committing thread. That builds the new
 * props object on top of the previous one ([decode]) and keeps it in [ViewPropsStage]. The UI thread
 * then only looks the object up and compares it with the one it has ([mount], [changedMask]).
 *
 * One decoder serves every view of its type, on any thread, so implementations must be stateless.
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
   * value in [defaults]: React sends a removed prop as `null`. Used by the default [decode].
   */
  protected abstract fun apply(props: P, indices: IntArray, values: Array<Any?>): P

  /**
   * The props that differ between [old] and [new], one bit for each prop index. Unchanged props share
   * their values between the two objects, so a reference check is enough for objects.
   */
  abstract fun changedMask(old: P, new: P): Long

  /**
   * Returns [base] with the [count] entries at [buf] applied: `count x { index: u8, tag: u8, [value] }`,
   * where a value follows [ENTRY_VALUE] in the format of the prop's converter, and [ENTRY_RESET]
   * resets the prop to its default.
   *
   * This one boxes each value through the prop's converter and calls [apply]. A generated decoder
   * overrides it to read each prop straight into its field, lists with [getDoubleList] and
   * [getStringList], which skip boxing each value up front.
   */
  protected open fun decode(base: P, buf: BinaryBuffer, count: Int): P {
    val indices = IntArray(count)
    val values = arrayOfNulls<Any?>(count)
    for (i in 0 until count) {
      val index = buf.getTag()
      indices[i] = index
      values[i] = when (buf.getTag()) {
        ENTRY_VALUE -> props[index].type.anyConverter.readFromBuffer(buf)
        else -> null
      }
    }
    return apply(base, indices, values)
  }

  /** The index of the prop named [name], or -1. */
  fun indexOf(name: String): Int = props.indexOfFirst { it.name == name }

  /** The props of a view that React set none of. */
  fun initial(): MountedViewProps<P> = MountedViewProps(this, defaults(), 0L)

  /**
   * Mounts the props staged under [handle] on top of [mounted], the props the view has (null for a new
   * view). Every commit sends the handle of the view's props, changed or not; the handle the view has
   * is skipped.
   *
   * Returns null when there is nothing to do: the view has these props, none of them differs, or the
   * handle was released. A handle is released when a later commit replaced its props; that commit's
   * mount item carries the newer handle.
   */
  fun mount(handle: Long, mounted: MountedViewProps<P>?): PropsDiff<P>? {
    if (handle == 0L || (mounted != null && handle == mounted.handle)) {
      return null
    }
    @Suppress("UNCHECKED_CAST")
    val props = ViewPropsStage.get(handle) as P? ?: return null
    // The first props of a view are all new to it, set by React or not.
    val changed = if (mounted == null) allPropsMask() else changedMask(mounted.props, props)
    if (changed == 0L) {
      return null
    }
    return PropsDiff(mounted, MountedViewProps(this, props, handle), changed)
  }

  internal fun allPropsMask(): Long =
    if (props.size == MAX_PROPS) -1L else (1L shl props.size) - 1

  /**
   * Builds the props object the committing thread's bridge buffer describes, [length] bytes in the
   * layout `ViewPropsCodec::stage` writes, and stages it. Returns its handle.
   */
  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/views/ViewPropsCodec.h")
  private fun stageEncoded(length: Int): Long {
    val buf = sharedView().rewind(length)
    val baseHandle = buf.getLong()
    val count = buf.getInt()
    // The Fabric props that carry the base own it until the commit ends, so it can't be released yet.
    @Suppress("UNCHECKED_CAST")
    val base = if (baseHandle == 0L) defaults() else ViewPropsStage.get(baseHandle) as P? ?: defaults()
    val handle = ViewPropsStage.put(decode(base, buf, count))
    repeat(buf.getInt()) {
      ViewPropsStage.release(buf.getLong())
    }
    return handle
  }

  /**
   * Writes the prop names and types into the shared bridge buffer, in the order native code indexes
   * them: `count: i32, count x { name: string, typeCodes: intArray }`. Returns the payload's length.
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
      }
    } catch (overflow: BufferOverflowException) {
      throw IllegalArgumentException("The view's props do not fit in the bridge buffer", overflow)
    }
    return buf.position
  }

  companion object {
    /** One bit for each prop in the 64-bit sets [PropsDiff.changedProps] holds. */
    const val MAX_PROPS = 64

    /** Entry tags of the payload, as `ViewPropsCodec::kEntryValue`/`kEntryReset` write them. */
    const val ENTRY_VALUE = 1
    const val ENTRY_RESET = 0

    /**
     * One view of each thread's bridge buffer, made once. The bridge buffer of a thread never moves,
     * so a view made from it stays valid; [stageEncoded] only rewinds it.
     */
    private val sharedViews = ThreadLocal.withInitial { BinaryBuffer.newSharedView() }

    private class ThreadView(val thread: Thread, val buf: BinaryBuffer)

    /**
     * The view of the thread that staged last. Props are staged on the JS thread almost always, and
     * this check is cheaper than a `ThreadLocal` lookup, which reads a weak reference through JNI.
     */
    @Volatile
    private var lastView: ThreadView? = null

    private fun sharedView(): BinaryBuffer {
      val thread = Thread.currentThread()
      val last = lastView
      if (last != null && last.thread === thread) {
        return last.buf
      }
      return ThreadView(thread, sharedViews.get()!!).also { lastView = it }.buf
    }
  }
}

/** PROTOTYPE. The props a view has mounted, and the handle they were staged under (0 for the defaults). */
class MountedViewProps<P : Any> internal constructor(
  val decoder: ViewPropsDecoder<P>,
  val props: P,
  /** A later commit that sends this handle again is skipped. */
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
