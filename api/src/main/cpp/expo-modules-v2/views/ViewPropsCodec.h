#pragma once

#include <cstddef>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

#include <jsi/jsi.h>

#include <expo-modules-v2/descriptor/ExpectedType.h>
#include <expo-modules-v2/descriptor/ViewPropSpec.h>
#include <expo-modules-v2/views/EncodedViewProps.h>

namespace expo::modules::v2::views {
  /**
   * PROTOTYPE. Encodes the props of one view type: picks the view's own props out of a props object and
   * encodes each into the bridge's binary format with the type the Kotlin decoder declared for it.
   *
   * Encoding needs no JNI: it runs on the thread that commits the props, and the JVM only sees the
   * bytes when the UI thread mounts them. Knows nothing about React Native or JNI, so desktop tests run
   * the same code against Hermes. Holds no state past construction and is safe on any thread.
   */
  class ViewPropsCodec {
  public:
    /** Encodes the props [props] describes, as `JViewPropsDecoder::encodeSpec` reads them. */
    explicit ViewPropsCodec(std::vector<descriptor::ViewPropSpec> props);

    ViewPropsCodec(const ViewPropsCodec&) = delete;
    ViewPropsCodec& operator=(const ViewPropsCodec&) = delete;

    [[nodiscard]] size_t propCount() const { return props_.size(); }

    [[nodiscard]] const std::string& nameAt(size_t index) const { return props_[index].name; }

    [[nodiscard]] const ExpectedType& typeAt(size_t index) const { return props_[index].type; }

    /** The index of the prop named [name], or nullopt when it isn't one of the view's props. */
    [[nodiscard]] std::optional<size_t> indexOf(std::string_view name) const;

    /**
     * Whether the prop at [index] stays in the raw props as it is (a string, a number or a boolean),
     * for the view manager to read there. Such props are never encoded.
     */
    [[nodiscard]] bool isInline(size_t index) const { return props_[index].isInline; }

    /** Whether [name] is one of the view's props that travels encoded, so out of the raw props. */
    [[nodiscard]] bool isEncoded(std::string_view name) const {
      const auto index = indexOf(name);
      return index.has_value() && !props_[*index].isInline;
    }

    /**
     * Encodes [values], each the value of the prop at its index, on top of [previous] (null before the
     * first update). `null` and `undefined` reset a prop to its default; a value that doesn't encode
     * changes nothing. Returns null when nothing changed, so the caller keeps [previous].
     */
    [[nodiscard]] EncodedViewProps::Shared encode(
      facebook::jsi::Runtime& rt,
      const std::vector<std::pair<size_t, facebook::jsi::Value>>& values,
      const EncodedViewProps::Shared& previous
    ) const;

    /**
     * Picks the view's props out of [props] and encodes them like [encode]. With [skipInline], inline
     * props are left out: React Native carries them in the raw props.
     */
    [[nodiscard]] EncodedViewProps::Shared encodeObject(
      facebook::jsi::Runtime& rt,
      const facebook::jsi::Object& props,
      const EncodedViewProps::Shared& previous,
      bool skipInline = false
    ) const;

  private:
    std::vector<descriptor::ViewPropSpec> props_;
    // Keys view into the names in `props_`, which never changes after construction.
    std::unordered_map<std::string_view, size_t> indexes_;
  };
} // namespace expo::modules::v2::views
