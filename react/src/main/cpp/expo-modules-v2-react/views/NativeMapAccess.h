#pragma once

#include <jni.h>

#include <folly/dynamic.h>

namespace expo::modules::v2::react::views {
  /**
   * The `folly::dynamic` that a Java `ReadableNativeMap` [map] holds, read in place, or null when the
   * map was consumed. React Native's C++ hands props to Java in such maps (mount items,
   * `synchronouslyUpdateViewOnUIThread`). The map must outlive the result, and nothing may change it
   * meanwhile.
   */
  const folly::dynamic* nativeMapContents(jobject map);
} // namespace expo::modules::v2::react::views
