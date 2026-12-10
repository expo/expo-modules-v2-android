package io.github.expo.modules.v2.react.views;

import com.facebook.react.bridge.ReadableMap;
import com.facebook.react.uimanager.ReactStylesDiffMap;

/**
 * The map that a {@link ReactStylesDiffMap} wraps. Kotlin code of another module can't read the
 * {@code internal} property; React Native names its getter {@code internal_backingMap} for Java.
 */
final class StylesDiffMapAccess {
  private StylesDiffMapAccess() {
  }

  static ReadableMap backingMapOf(ReactStylesDiffMap props) {
    return props.internal_backingMap();
  }
}
