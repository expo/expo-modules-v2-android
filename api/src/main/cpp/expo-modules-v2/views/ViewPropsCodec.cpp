#include <expo-modules-v2/views/ViewPropsCodec.h>

#include <exception>

#include <kolibri/binary/BinaryBuffer.h>
#include <kolibri/env.h>

#include <expo-modules-v2/converter/encoders/BufferEncode.h>
#include <expo-modules-v2/utils/Log.h>
#include <expo-modules-v2/views/StagedViewProps.h>

namespace expo::modules::v2::views {
  ViewPropsCodec::ViewPropsCodec(JNIEnv* env, jobject decoder)
    : props_(kolibri::UnownedRef<JViewPropsDecoder>(decoder)->encodeSpec(env)),
      decoder_(kolibri::GlobalRef<JViewPropsDecoder>::make(env, decoder)) {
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

  ViewPropsCodec::StageResult ViewPropsCodec::stage(
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Object& props,
    const int64_t baseHandle
  ) const {
    const facebook::jsi::Array names = props.getPropertyNames(rt);
    const size_t nameCount = names.size(rt);

    // The committing thread's bridge buffer holds the payload until the decoder has read it.
    const kolibri::binary::BinaryBuffer::Claim claim;
    if (!claim) {
      logLine("View props were not applied: the bridge buffer is in use");
      return {};
    }
    kolibri::binary::BinaryBuffer& out = claim.buffer();
    out.clear();
    out.write<int64_t>(baseHandle);
    const size_t countAt = out.size();
    out.write<int32_t>(0);

    int32_t count = 0;
    bool onlyOwnProps = true;
    uint64_t ownProps = 0;
    for (size_t i = 0; i < nameCount; i++) {
      const facebook::jsi::String name = names.getValueAtIndex(rt, i).getString(rt);
      const auto index = indexOf(name.utf8(rt));
      if (!index) {
        onlyOwnProps = false;
        continue;
      }
      ownProps |= uint64_t{1} << *index;
      const facebook::jsi::Value value = props.getProperty(rt, name);
      const size_t start = out.size();
      out.write<uint8_t>(static_cast<uint8_t>(*index));
      if (value.isNull() || value.isUndefined()) {
        out.write<uint8_t>(kEntryReset);
      } else {
        out.write<uint8_t>(kEntryValue);
        try {
          encodeToBuffer(rt, value, props_[*index].type, out);
        } catch (const std::exception& error) {
          // As on iOS: a value that doesn't encode changes no prop. A later update can still set it.
          out.setSize(start);
          logLine("View prop '" + props_[*index].name + "' was not applied: " + error.what());
          continue;
        }
      }
      count++;
    }
    if (count == 0) {
      return {.handle = 0, .onlyOwnProps = onlyOwnProps, .ownProps = ownProps};
    }
    out.writeAt<int32_t>(countAt, count);

    const size_t releasedAt = out.size();
    out.write<int32_t>(0);
    const size_t released = StagedViewProps::drainReleased(out, kMaxReleasedPerStage);
    out.writeAt<int32_t>(releasedAt, static_cast<int32_t>(released));

    return {
      .handle = decoder_->stageEncoded(kolibri::getEnv(), static_cast<jint>(out.size())),
      .onlyOwnProps = onlyOwnProps,
      .ownProps = ownProps,
    };
  }
} // namespace expo::modules::v2::views
