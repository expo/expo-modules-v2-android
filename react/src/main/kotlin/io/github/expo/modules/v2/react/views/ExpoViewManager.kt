package io.github.expo.modules.v2.react.views

import android.view.View
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.uimanager.ReactStylesDiffMap
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.ViewManagerDelegate
import io.github.expo.modules.v2.views.ViewPropsDecoder

class ExpoViewDefinition<V : ExpoNativeView<P>, P : Any>(
  val name: String,
  val decoder: ViewPropsDecoder<P>,
  val createView: (ThemedReactContext) -> V,
)

class ExpoViewManager<V : ExpoNativeView<P>, P : Any>(
  private val definition: ExpoViewDefinition<V, P>,
) : SimpleViewManager<V>() {
  override fun getName(): String = definition.name

  override fun createViewInstance(reactContext: ThemedReactContext): V =
    definition.createView(reactContext)

  override fun updateProperties(viewToUpdate: V, props: ReactStylesDiffMap) {
    // React Native hands each entry to the delegate, already converted: the base view props go to
    // their setters, and `ExpoPropsDelegate` keeps the handle of the view's own props. One pass, so the
    // map never builds its `localMap`, which would convert every value through JNI a second time.
    handle = 0L
    super.updateProperties(viewToUpdate, props)
    viewToUpdate.mount(handle, decoder)
    viewToUpdate.mountInitialIfNeeded(decoder)
  }

  // Typed with `View`, not `V`: the delegate's methods then erase to the interface's own signatures.
  @Suppress("UNCHECKED_CAST")
  override fun getDelegate(): ViewManagerDelegate<V> =
    ExpoPropsDelegate(super.getDelegate() as ViewManagerDelegate<View>) as ViewManagerDelegate<V>

  private val decoder = definition.decoder

  // Scratch for one update, on the UI thread only.
  private var handle = 0L

  /** Keeps the handle of the view's props; passes the base view props on to [base]. */
  private inner class ExpoPropsDelegate(private val base: ViewManagerDelegate<View>) : ViewManagerDelegate<View> {
    // The JVM names of the interface's Kotlin methods. React Native compiles the interface with
    // `jvmDefault = NO_COMPATIBILITY`; this module does not, so Kotlin also puts the interface's
    // `javaCompat_` defaults (JVM name `setProperty`) in this class, which would clash with a plain
    // override. Those defaults call these.
    @Suppress("INAPPLICABLE_JVM_NAME")
    @JvmName("kotlinCompat\$setProperty")
    override fun setProperty(view: View, propName: String, value: Any?) {
      if (propName == PROPS_HANDLE_KEY) {
        // A double, as every number a `ReadableNativeMap` holds. Handles stay below 2^53.
        handle = (value as? Double)?.toLong() ?: 0L
      } else {
        base.setProperty(view, propName, value)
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
