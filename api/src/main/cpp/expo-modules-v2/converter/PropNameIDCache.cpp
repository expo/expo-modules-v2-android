#include <expo-modules-v2/converter/PropNameIDCache.h>

#include <string>

#include <expo-modules-v2/converter/JsiStringCodec.h>
#include <expo-modules-v2/records/RecordRegistry.h>
#include <expo-modules-v2/utils/Throw.h>

namespace expo::modules::v2 {
  PropNameIDCache& PropNameIDCache::threadLocal() {
    thread_local PropNameIDCache cache;
    return cache;
  }

  PropNameIDCache& PropNameIDCache::get(facebook::jsi::Runtime& rt) {
    PropNameIDCache& cache = threadLocal();
    cache.activate(rt);
    return cache;
  }

  void PropNameIDCache::clearForRuntime(const facebook::jsi::Runtime& rt) noexcept {
    PropNameIDCache& cache = threadLocal();
    if (cache.runtime_ == &rt) {
      cache.clear();
    }
  }

  void PropNameIDCache::activate(facebook::jsi::Runtime& rt) {
    if (runtime_ == &rt) {
      return;
    }

    clear();
    runtime_ = &rt;
  }

  void PropNameIDCache::clear() noexcept {
    recordsBySchema_.clear();
    asciiNames_.clear();
    runtime_ = nullptr;
  }

  const facebook::jsi::PropNameID* PropNameIDCache::forAscii(
    facebook::jsi::Runtime& rt,
    const std::string_view key
  ) {
    // A longer key is never cached, so it can skip the lookup too.
    if (key.size() > config::kMaxCachedPropertyNameLength) {
      return nullptr;
    }

    activate(rt);
    return &asciiNames_.getOrInsert(key, [&] {
      return facebook::jsi::PropNameID::forAscii(rt, key.data(), key.size());
    });
  }

  facebook::jsi::PropNameID PropNameIDCache::forJString(
    facebook::jsi::Runtime& rt,
    JNIEnv* env,
    jstring name
  ) {
    if (name == nullptr) [[unlikely]] {
      return facebook::jsi::PropNameID::forAscii(rt, "", 0);
    }

    const jsize length = env->GetStringLength(name);
    if (static_cast<size_t>(length) <= config::kMaxCachedPropertyNameLength) [[likely]] {
      jchar units[config::kMaxCachedPropertyNameLength];
      env->GetStringRegion(name, 0, length, units);
      char ascii[config::kMaxCachedPropertyNameLength];
      jchar accumulator = 0;
      for (jsize i = 0; i < length; ++i) {
        accumulator |= units[i];
        ascii[i] = static_cast<char>(units[i]);
      }

      if (accumulator < 0x80) [[likely]] {
        const std::string_view key{ascii, static_cast<size_t>(length)};
        if (const facebook::jsi::PropNameID* cached = forAscii(rt, key)) {
          return facebook::jsi::PropNameID(rt, *cached);
        }
      }
    }
    return facebook::jsi::PropNameID::forString(rt, jsiStringFromJString(rt, env, name));
  }

  const RecordPropNames& PropNameIDCache::forRecord(
    facebook::jsi::Runtime& rt,
    const int32_t schemaId
  ) {
    activate(rt);

    const size_t index = static_cast<size_t>(schemaId);
    const bool hasNames = index < recordsBySchema_.size() && recordsBySchema_[index] != nullptr;
    if (hasNames) [[likely]] {
      return *recordsBySchema_[index];
    }
    return createRecordNames(rt, schemaId);
  }

  const RecordPropNames& PropNameIDCache::createRecordNames(
    facebook::jsi::Runtime& rt,
    const int32_t schemaId
  ) {
    if (schemaId < 0) {
      throwInvalidArgument({"Invalid record schema id ", std::to_string(schemaId)});
    }

    const RecordSchema& schema = RecordRegistry::get(schemaId);
    std::vector<facebook::jsi::PropNameID> names;
    names.reserve(schema.fields.size());
    for (const RecordFieldSpec& field: schema.fields) {
      names.emplace_back(facebook::jsi::PropNameID::forUtf8(rt, field.name));
    }

    const auto index = static_cast<size_t>(schemaId);
    if (index >= recordsBySchema_.size()) {
      recordsBySchema_.resize(index + 1);
    }
    recordsBySchema_[index] = std::make_unique<RecordPropNames>(RecordPropNames{
      .schema = &schema,
      .fieldNames = std::move(names)
    });
    return *recordsBySchema_[index];
  }
}
