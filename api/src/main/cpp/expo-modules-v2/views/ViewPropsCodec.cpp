#include <expo-modules-v2/views/ViewPropsCodec.h>

#include <array>
#include <exception>

#include <kolibri/binary/BinaryBuffer.h>

#include <expo-modules-v2/Config.h>
#include <expo-modules-v2/converter/encoders/BufferEncode.h>
#include <expo-modules-v2/utils/Log.h>

namespace expo::modules::v2::views {
  ViewPropsCodec::ViewPropsCodec(std::vector<descriptor::ViewPropSpec> props) : props_(std::move(props)) {
    indexes_.reserve(props_.size());
    for (size_t i = 0; i < props_.size(); i++) {
      indexes_.emplace(props_[i].name, i);
    }
  }

  std::optional<size_t> ViewPropsCodec::indexOf(std::string_view name) const {
    const auto entry = indexes_.find(name);
    if (entry == indexes_.end()) {
      return std::nullopt;
    }
    return entry->second;
  }

  EncodedViewProps::Shared ViewPropsCodec::encode(
    facebook::jsi::Runtime& rt,
    const std::vector<std::pair<size_t, facebook::jsi::Value>>& values,
    const EncodedViewProps::Shared& previous
  ) const {
    if (values.empty()) {
      return nullptr;
    }

    // The committing thread's bridge buffer is scratch space: the changed values are encoded into it
    // one after another, then copied into the new props in one block, because the bytes must outlive
    // the commit.
    const kolibri::binary::BinaryBuffer::Claim claim;
    if (!claim) {
      logLine("View props were not applied: the bridge buffer is in use");
      return nullptr;
    }
    kolibri::binary::BinaryBuffer& scratch = claim.buffer();
    scratch.clear();

    // A view has at most `config::kMaxViewProps` props, each named once in [values].
    std::array<EncodedViewProps::Change, config::kMaxViewProps> changes{};
    std::array<size_t, config::kMaxViewProps> starts{};
    size_t changeCount = 0;

    for (const auto& [index, value] : values) {
      if (value.isNull() || value.isUndefined()) {
        changes[changeCount++] = {.index = index, .reset = true, .bytes = nullptr, .size = 0};
        continue;
      }

      const size_t start = scratch.size();
      try {
        encodeToBuffer(rt, value, props_[index].type, scratch);
      } catch (const std::exception& error) {
        // As on iOS: a value that doesn't encode changes no prop. A later update can still set it.
        scratch.setSize(start);
        logLine("View prop '" + props_[index].name + "' was not applied: " + error.what());
        continue;
      }
      starts[changeCount] = start;
      changes[changeCount++] = {.index = index, .reset = false, .bytes = nullptr, .size = scratch.size() - start};
    }

    if (changeCount == 0) {
      return nullptr;
    }
    // The scratch buffer doesn't move, so the bytes can be pointed at once encoding is done.
    for (size_t i = 0; i < changeCount; i++) {
      if (!changes[i].reset) {
        changes[i].bytes = scratch.data() + starts[i];
      }
    }
    return EncodedViewProps::create(
      previous.get(),
      props_.size(),
      EncodedViewProps::nextRevision(),
      changes.data(),
      changeCount
    );
  }

  EncodedViewProps::Shared ViewPropsCodec::encodeObject(
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Object& props,
    const EncodedViewProps::Shared& previous,
    const bool skipInline
  ) const {
    const facebook::jsi::Array names = props.getPropertyNames(rt);
    const size_t count = names.size(rt);

    std::vector<std::pair<size_t, facebook::jsi::Value>> values;
    for (size_t i = 0; i < count; i++) {
      const facebook::jsi::String name = names.getValueAtIndex(rt, i).getString(rt);
      if (const auto index = indexOf(name.utf8(rt)); index && !(skipInline && props_[*index].isInline)) {
        values.emplace_back(*index, props.getProperty(rt, name));
      }
    }
    return encode(rt, values, previous);
  }
} // namespace expo::modules::v2::views
