package io.github.expo.modules.v2.react.views

import com.facebook.react.uimanager.ReactStylesDiffMap
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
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
    // The base view props first, so `didUpdateProps` sees the view with its new style and layout.
    // Neither the handle nor the inline props are props any setter knows, so the base view manager
    // skips them.
    super.updateProperties(viewToUpdate, props)

    // A double, as every number a `ReadableNativeMap` holds: handles count up from 1, so they stay
    // exact far past any number of props updates an app makes (2^53).
    val handle = if (props.hasKey(ENCODED_PROPS_KEY)) {
      props.getDouble(ENCODED_PROPS_KEY, 0.0).toLong()
    } else {
      0L
    }

    val inlineCount = readInlineProps(props)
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

  private val decoder = definition.decoder
  private val inlinePropIndices: IntArray = decoder.inlineKinds.indices
    .filter { decoder.inlineKinds[it] != ViewPropsDecoder.INLINE_NONE }
    .toIntArray()
  private val inlinePropNames: Array<String> = Array(inlinePropIndices.size) {
    decoder.props[inlinePropIndices[it]].name
  }

  // Scratch for one update, on the UI thread only. The decoder copies what it keeps.
  private val inlineIndices = IntArray(inlinePropIndices.size)
  private val inlineValues = arrayOfNulls<Any?>(inlinePropIndices.size)

  /**
   * Reads the view's inline props present in [props] into [inlineIndices] and [inlineValues]; a
   * removed prop comes as null. Returns how many there are.
   */
  private fun readInlineProps(props: ReactStylesDiffMap): Int {
    var count = 0
    for (k in inlinePropIndices.indices) {
      val name = inlinePropNames[k]
      if (!props.hasKey(name)) {
        continue
      }
      val index = inlinePropIndices[k]
      inlineIndices[count] = index
      inlineValues[count] = if (props.isNull(name)) {
        null
      } else {
        when (decoder.inlineKinds[index]) {
          ViewPropsDecoder.INLINE_STRING -> props.getString(name)
          ViewPropsDecoder.INLINE_DOUBLE -> props.getDouble(name, 0.0)
          ViewPropsDecoder.INLINE_FLOAT -> props.getFloat(name, 0f)
          ViewPropsDecoder.INLINE_INT -> props.getInt(name, 0)
          else -> props.getBoolean(name, false)
        }
      }
      count++
    }
    return count
  }

  companion object {
    /** Must stay in sync with `kEncodedPropsKey` in `ExpoViewComponentDescriptor.h`. */
    const val ENCODED_PROPS_KEY = "__expoViewProps"
  }
}
