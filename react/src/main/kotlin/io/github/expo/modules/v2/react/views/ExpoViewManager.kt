package io.github.expo.modules.v2.react.views

import android.view.View
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.uimanager.ReactStylesDiffMap
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.ViewManagerDelegate
import io.github.expo.modules.v2.views.EncodedViewPropsReader
import io.github.expo.modules.v2.views.ViewPropsDecoder
import io.github.expo.modules.v2.views.ViewPropsNatives

class ExpoViewDefinition<V : ExpoNativeView<P>, P : Any>(
  val name: String,
  val decoder: ViewPropsDecoder<P>,
  val createView: (ThemedReactContext) -> V,
  internal val reader: EncodedViewPropsReader = ViewPropsNatives,
)

class ExpoViewManager<V : ExpoNativeView<P>, P : Any>(
  private val definition: ExpoViewDefinition<V, P>,
) : SimpleViewManager<V>() {
  override fun getName(): String = definition.name

  override fun createViewInstance(reactContext: ThemedReactContext): V =
    definition.createView(reactContext)

  override fun updateProperties(viewToUpdate: V, props: ReactStylesDiffMap) {
    // React Native hands each entry to the delegate, already converted: the base view props go to
    // their setters, and `ExpoPropsDelegate` keeps the handle and the inline props. One pass, so the
    // map never builds its `localMap`, which would convert every value through JNI a second time.
    handle = 0L
    inlineCount = 0
    super.updateProperties(viewToUpdate, props)

    if (handle != 0L || inlineCount > 0) {
      try {
        viewToUpdate.mountUpdate(
          handle,
          inlineIndices,
          inlineValues,
          inlineCount,
          decoder,
          definition.reader
        )
      } finally {
        inlineValues.fill(null, 0, inlineCount)
      }
    }
    viewToUpdate.mountInitialIfNeeded(decoder)
  }

  // Typed with `View`, not `V`: the delegate's methods then erase to the interface's own signatures.
  @Suppress("UNCHECKED_CAST")
  override fun getDelegate(): ViewManagerDelegate<V> =
    ExpoPropsDelegate(super.getDelegate() as ViewManagerDelegate<View>) as ViewManagerDelegate<V>

  private val decoder = definition.decoder

  /** The slot in [inlinePropIndices] of each inline prop, by name. */
  private val inlineSlots: Map<String, Int> = decoder.inlineKinds.indices
    .filter { decoder.inlineKinds[it] != ViewPropsDecoder.INLINE_NONE }
    .withIndex()
    .associate { (slot, index) -> decoder.props[index].name to slot }
  private val inlinePropIndices: IntArray = decoder.inlineKinds.indices
    .filter { decoder.inlineKinds[it] != ViewPropsDecoder.INLINE_NONE }
    .toIntArray()

  // Scratch for one update, on the UI thread only. The decoder copies what it keeps.
  private var handle = 0L
  private var inlineCount = 0
  private val inlineIndices = IntArray(inlinePropIndices.size)
  private val inlineValues = arrayOfNulls<Any?>(inlinePropIndices.size)

  /** Keeps the handle and the inline props of the update; passes the other props on to [base]. */
  private inner class ExpoPropsDelegate(private val base: ViewManagerDelegate<View>) : ViewManagerDelegate<View> {
    // The JVM names of the interface's Kotlin methods. React Native compiles the interface with
    // `jvmDefault = NO_COMPATIBILITY`; this module does not, so Kotlin also puts the interface's
    // `javaCompat_` defaults (JVM name `setProperty`) in this class, which would clash with a plain
    // override. Those defaults call these.
    @Suppress("INAPPLICABLE_JVM_NAME")
    @JvmName("kotlinCompat\$setProperty")
    override fun setProperty(view: View, propName: String, value: Any?) {
      val slot = inlineSlots[propName]
      when {
        slot != null -> setInline(slot, value)
        // A double, as every number a `ReadableNativeMap` holds: handles count up from 1, so they
        // stay exact far past any number of props updates an app makes (2^53).
        propName == ENCODED_PROPS_KEY -> handle = (value as? Double)?.toLong() ?: 0L
        else -> base.setProperty(view, propName, value)
      }
    }

    @Suppress("INAPPLICABLE_JVM_NAME")
    @JvmName("kotlinCompat\$receiveCommand")
    override fun receiveCommand(view: View, commandName: String, args: ReadableArray) =
      base.receiveCommand(view, commandName, args)
  }

  /** A removed prop comes as null. Numbers come as doubles, as `ReadableNativeMap` holds them. */
  private fun setInline(slot: Int, value: Any?) {
    val index = inlinePropIndices[slot]
    inlineIndices[inlineCount] = index
    inlineValues[inlineCount] = when {
      value == null -> null
      decoder.inlineKinds[index] == ViewPropsDecoder.INLINE_FLOAT -> (value as Double).toFloat()
      decoder.inlineKinds[index] == ViewPropsDecoder.INLINE_INT -> (value as Double).toInt()
      else -> value
    }
    inlineCount++
  }

  companion object {
    /** Must stay in sync with `kEncodedPropsKey` in `ExpoViewComponentDescriptor.h`. */
    const val ENCODED_PROPS_KEY = "__expoViewProps"
  }
}
