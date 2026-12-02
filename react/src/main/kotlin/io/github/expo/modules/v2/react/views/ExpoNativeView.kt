package io.github.expo.modules.v2.react.views

import android.content.Context
import android.widget.FrameLayout
import io.github.expo.modules.v2.views.EncodedViewPropsReader
import io.github.expo.modules.v2.views.MountedViewProps
import io.github.expo.modules.v2.views.PropsDiff
import io.github.expo.modules.v2.views.ViewPropsDecoder

abstract class ExpoNativeView<P : Any>(
  context: Context
) : FrameLayout(context) {
  var mountedProps: MountedViewProps<P>? = null
    private set

  /** The current props, or null before the first [didUpdateProps]. */
  val props: P?
    get() = mountedProps?.props

  /**
   * Called on the UI thread when the view gets new props, with what changed since the props it had.
   * The first call has all props, also when React set none of them.
   */
  open fun didUpdateProps(diff: PropsDiff<P>) = Unit

  /**
   * Mounts one props update: the encoded props [handle] stands for (0 when none changed), and the
   * first [inlineCount] inline props the view manager read from the raw props. When the handle no
   * longer resolves, the inline props still mount; a later update brings the encoded ones.
   */
  internal fun mountUpdate(
    handle: Long,
    inlineIndices: IntArray,
    inlineValues: Array<Any?>,
    inlineCount: Int,
    decoder: ViewPropsDecoder<P>,
    reader: EncodedViewPropsReader
  ) {
    val propsDiff = decoder.mountUpdate(
      handle,
      reader,
      inlineIndices,
      inlineValues,
      inlineCount,
      mountedProps
    )

    if (propsDiff != null) {
      apply(propsDiff)
    }
  }

  /** Gives a view that React set none of the props of its defaults, once. */
  internal fun mountInitialIfNeeded(decoder: ViewPropsDecoder<P>) {
    if (mountedProps == null) {
      apply(
        PropsDiff(
          old = null,
          new = decoder.initial(),
          changedProps = decoder.allPropsMask()
        )
      )
    }
  }

  private fun apply(diff: PropsDiff<P>) {
    mountedProps = diff.new
    didUpdateProps(diff)
  }
}
