package io.github.expo.modules.v2.react.views

import android.view.View
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.ReadableNativeMap
import com.facebook.react.uimanager.ReactStylesDiffMap
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.ViewManagerDelegate
import io.github.expo.modules.v2.views.ViewPropsNatives

/**
 * Stages the own props named [names] that [props] holds on top of the props of a handle, and returns
 * the new handle, which the caller owns, or 0 when no prop changed. [NativeOwnPropsStager] in the app;
 * tests replace it, as the JVM can't run the native codec.
 */
internal fun interface OwnPropsStager {
  fun stage(baseHandle: Long, props: ReadableMap, names: List<String>): Long
}

/**
 * Reads a `ReadableNativeMap`, as React Native's C++ sends props, in place in native code. Any other
 * map (a `JavaOnlyMap` from the Java Animated driver) is copied into Java values first.
 */
private class NativeOwnPropsStager(private val viewName: String) : OwnPropsStager {
  private var codec = 0L

  override fun stage(baseHandle: Long, props: ReadableMap, names: List<String>): Long {
    if (codec == 0L) {
      codec = ExpoViewRegistry.codecOf(viewName)
      if (codec == 0L) {
        return 0L
      }
    }
    if (props is ReadableNativeMap) {
      val staged = ExpoViewRegistry.stageNativeMap(codec, props, baseHandle)
      if (staged != ExpoViewRegistry.UNREADABLE_MAP) {
        return staged
      }
    }
    val values = props.toHashMap()
    return ViewPropsNatives.stageValues(
      codec,
      Array<Any?>(names.size) { names[it] },
      Array<Any?>(names.size) { values[names[it]] },
      baseHandle,
    )
  }
}

class ExpoViewManager<V : ExpoNativeView<P>, P : Any> internal constructor(
  private val definition: ExpoViewDefinition<V, P>,
  private val stager: OwnPropsStager,
) : SimpleViewManager<V>() {
  constructor(definition: ExpoViewDefinition<V, P>) : this(definition, NativeOwnPropsStager(definition.name))

  override fun getName(): String {
    return definition.name
  }

  override fun createViewInstance(reactContext: ThemedReactContext): V {
    return definition.createView(reactContext)
  }

  override fun updateProperties(viewToUpdate: V, props: ReactStylesDiffMap) {
    handle = 0L
    ownNames.clear()

    super.updateProperties(viewToUpdate, props)

    viewToUpdate.apply {
      if (ownNames.isEmpty()) {
        mount(handle, decoder)
      } else {
        mount(handle, decoder) { baseHandle ->
          stager.stage(baseHandle, StylesDiffMapAccess.backingMapOf(props), ownNames)
        }
      }
      mountInitialIfNeeded(decoder)
    }
  }

  override fun getDelegate(): ViewManagerDelegate<V> {
    @Suppress("UNCHECKED_CAST")
    return ExpoPropsDelegate(super.getDelegate() as ViewManagerDelegate<View>) as ViewManagerDelegate<V>
  }

  private val decoder = definition.decoder

  private val propNames: Set<String> = decoder.props.mapTo(HashSet()) { it.name }

  // Scratch for one update, on the UI thread only.
  private var handle = 0L
  private val ownNames = ArrayList<String>()

  /**
   * Keeps the handle of the view's props, and the values of the view's own props, which come only
   * from React Native's Animated driver; passes the base view props on to [base].
   */
  private inner class ExpoPropsDelegate(private val base: ViewManagerDelegate<View>) : ViewManagerDelegate<View> {
    @Suppress("INAPPLICABLE_JVM_NAME")
    @JvmName("kotlinCompat\$setProperty")
    override fun setProperty(view: View, propName: String, value: Any?) {
      when (propName) {
        PROPS_HANDLE_KEY -> {
          // A double, as every number a `ReadableNativeMap` holds. Handles stay below 2^53.
          handle = (value as? Double)?.toLong() ?: 0L
        }

        in propNames -> {
          // `cloneProps` never leaves an own prop in the raw props. The Animated driver sends them
          // around it: straight to the view (`synchronouslyUpdateViewOnUIThread`), or merged into the
          // raw props after `cloneProps`. They are staged from the props map on top of the view's
          // props, so only the name is kept here.
          ownNames += propName
        }

        else -> base.setProperty(view, propName, value)
      }
    }

    @Suppress("INAPPLICABLE_JVM_NAME")
    @JvmName("kotlinCompat\$receiveCommand")
    override fun receiveCommand(view: View, commandName: String, args: ReadableArray) =
      base.receiveCommand(view, commandName, args)
  }

  companion object {
    /** Must stay in sync with `kPropsHandleKey` in `ExpoViewComponentDescriptor.h`. */
    const val PROPS_HANDLE_KEY = "__expoViewProps"
  }
}
