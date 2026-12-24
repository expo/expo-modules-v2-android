#pragma once

#include <optional>
#include <string_view>
#include <vector>

#include <folly/dynamic.h>
#include <jsi/jsi.h>
#include <react/renderer/core/RawPropsParser.h>

namespace expo::modules::v2::react::views {
  /**
   * The props object behind a `RawProps` in JSI mode and the runtime it belongs to. Valid only during
   * the `cloneProps` call that got the `RawProps`, on that call's thread.
   */
  struct JSIRawProps {
    facebook::jsi::Runtime& runtime;
    const facebook::jsi::Value& value;
  };

  /**
   * The props object of [rawProps] when it is in JSI mode, or nullopt when it is empty or built from
   * `folly::dynamic` (see [dynamicRawProps]).
   */
  std::optional<JSIRawProps> jsiRawProps(const facebook::react::RawProps& rawProps);

  /**
   * The `folly::dynamic` object behind [rawProps] when it is in dynamic mode, or nullptr when it is
   * empty or in JSI mode. React Native builds those from `folly::dynamic` where no JS runtime is
   * behind the props: Reanimated's commits on the UI thread, `setNativeProps`, `updateShadowTree`,
   * the native animation backend and layout animations. Valid while [rawProps] is, on any thread.
   *
   * `RawProps::getDynamic()` does the same from React Native 0.89; this one also reads 0.88.
   */
  const folly::dynamic* dynamicRawProps(const facebook::react::RawProps& rawProps);

  /**
   * The prop names that a prepared [parser] reads: those of the props type it was prepared for.
   */
  const std::vector<std::string_view>& rawPropsParserKeys(const facebook::react::RawPropsParser& parser);
} // namespace expo::modules::v2::react::views
