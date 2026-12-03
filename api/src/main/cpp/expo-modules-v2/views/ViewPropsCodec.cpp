#include <expo-modules-v2/views/ViewPropsCodec.h>

#include <atomic>
#include <cstring>
#include <exception>

#include <kolibri/binary/BinaryBuffer.h>
#include <kolibri/env.h>

#include <expo-modules-v2/converter/encoders/BufferEncode.h>
#include <expo-modules-v2/utils/Log.h>
#include <expo-modules-v2/views/StagedViewProps.h>

namespace expo::modules::v2::views {
  namespace {
    /** Numbers the codecs, for the runtime data keys of their names. */
    std::atomic<uint64_t> nextCodecNumber{1};

    /** Prop names up to this long are looked up in place; longer ones go through `utf8`. */
    constexpr size_t kMaxInPlaceName = 64;
  } // namespace

  ViewPropsCodec::ViewPropsCodec(JNIEnv* env, jobject decoder)
    : props_(kolibri::UnownedRef<JViewPropsDecoder>(decoder)->encodeSpec(env)),
      decoder_(kolibri::GlobalRef<JViewPropsDecoder>::make(env, decoder)),
      runtimeDataId_(0x6578706f, 0x7632, 0x1000, 0x8000, nextCodecNumber.fetch_add(1)) {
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

  std::shared_ptr<const ViewPropsCodec::RuntimeNames> ViewPropsCodec::namesIn(facebook::jsi::Runtime& rt) const {
    if (auto data = rt.getRuntimeData(runtimeDataId_)) {
      return std::static_pointer_cast<const RuntimeNames>(data);
    }
    auto names = std::make_shared<RuntimeNames>();
    names->ids.reserve(props_.size());
    for (const auto& prop : props_) {
      names->ids.push_back(facebook::jsi::PropNameID::forUtf8(rt, prop.name));
    }
    rt.setRuntimeData(runtimeDataId_, names);
    return names;
  }

  std::optional<size_t> ViewPropsCodec::indexOf(facebook::jsi::Runtime& rt, const facebook::jsi::String& name) const {
    char chars[kMaxInPlaceName];
    size_t length = 0;
    bool inPlace = true;
    // Hermes can hand an ASCII string over as UTF-16 units, so those are narrowed when they are ASCII.
    auto sink = [&](const bool ascii, const void* data, const size_t count) {
      if (!inPlace) {
        return;
      }
      if (length + count > kMaxInPlaceName) {
        inPlace = false;
        return;
      }
      if (ascii) {
        std::memcpy(chars + length, data, count);
      } else {
        const auto* units = static_cast<const char16_t*>(data);
        for (size_t i = 0; i < count; i++) {
          if (units[i] >= 0x80) {
            inPlace = false;
            return;
          }
          chars[length + i] = static_cast<char>(units[i]);
        }
      }
      length += count;
    };
    name.getStringData(rt, sink);
    if (!inPlace) {
      return indexOf(name.utf8(rt));
    }
    return indexOf(std::string_view(chars, length));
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
    // By the cached property names: a property read by a `jsi::String` looks the name up first.
    const std::shared_ptr<const RuntimeNames> ids = nameCount > 0 ? namesIn(rt) : nullptr;
    for (size_t i = 0; i < nameCount; i++) {
      const facebook::jsi::String name = names.getValueAtIndex(rt, i).getString(rt);
      const auto index = indexOf(rt, name);
      if (!index) {
        onlyOwnProps = false;
        continue;
      }
      ownProps |= uint64_t{1} << *index;
      const facebook::jsi::Value value = props.getProperty(rt, ids->ids[*index]);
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
