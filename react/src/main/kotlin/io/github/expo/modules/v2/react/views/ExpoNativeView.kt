package io.github.expo.modules.v2.react.views

import android.content.Context
import android.widget.FrameLayout
import io.github.expo.modules.v2.views.MountedViewProps
import io.github.expo.modules.v2.views.NativeView
import io.github.expo.modules.v2.views.PropsDiff
import io.github.expo.modules.v2.views.ViewPropsDecoder
import io.github.expo.modules.v2.views.ViewPropsStage

/**
 * The base of an Android view of Expo Modules v2. Mark a subclass with
 * [@ExpoView][io.github.expo.modules.v2.ExpoView] and give it a constructor that takes only a
 * [Context], and list it in `@ExpoModule(views = [...])`:
 *
 * ```kotlin
 * @ExpoView
 * class CardView(context: Context) : ExpoNativeView<CardProps>(context) {
 *   override fun didUpdateProps(diff: PropsDiff<CardProps>) {
 *     // The compiler plugin turns a lambda that only reads a prop into the prop's index.
 *     if (diff.changed { title }) {
 *       titleView.text = diff.newProps.title
 *     }
 *   }
 * }
 * ```
 */
abstract class ExpoNativeView<P : Any>(
  context: Context
) : FrameLayout(context), NativeView<P> {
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
   * The handle React sent last. A commit sends the handle of the view's props in every update; one that
   * sends this handle again changed none of them, so the props the view has stay, also those the
   * Animated driver set on top of them.
   */
  private var reactHandle = 0L

  /**
   * Mounts the props staged under [handle] (0 when the update has none) when React has not sent it
   * before. A released handle mounts nothing; a later update brings newer props.
   */
  internal fun mount(handle: Long, decoder: ViewPropsDecoder<P>) {
    if (handle != 0L && handle != reactHandle) {
      reactHandle = handle
      mountStaged(handle, decoder)
    }
  }

  /**
   * As [mount], with own props that came as values: the Animated driver sends them straight to the
   * view, or merges them into the raw props after `cloneProps`, so they are newer than the props of
   * [handle]. [stage] stages them on top of the props of the handle it gets (the props of [handle] when
   * React sends it for the first time, else the props the view has) and returns the new handle, or 0
   * when no prop changed. The result is mounted in one update.
   */
  internal fun mount(
    handle: Long,
    decoder: ViewPropsDecoder<P>,
    stage: (baseHandle: Long) -> Long,
  ) {
    val fromReact = handle != 0L && handle != reactHandle
    if (fromReact) {
      reactHandle = handle
    }
    @Suppress("UNCHECKED_CAST")
    val base = (if (fromReact) ViewPropsStage.get(handle) as P? else null) ?: mountedProps?.props
    // The base's own handle may be released at any time by the commit that owns it, so it is staged on
    // a handle that this call owns.
    val baseHandle = if (base != null) ViewPropsStage.put(base) else 0L
    val staged = try {
      stage(baseHandle)
    } finally {
      if (baseHandle != 0L) {
        ViewPropsStage.release(baseHandle)
      }
    }
    when {
      staged != 0L -> try {
        mountStaged(staged, decoder)
      } finally {
        // The mounted props keep the object; the handle only names it.
        ViewPropsStage.release(staged)
      }

      // The values are those of the base: what React sent, if anything, is what the view gets.
      fromReact -> mountStaged(handle, decoder)
    }
  }

  private fun mountStaged(handle: Long, decoder: ViewPropsDecoder<P>) {
    decoder.mount(handle, mountedProps)?.let(::apply)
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
