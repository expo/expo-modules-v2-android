#include <expo-modules-v2/converter/JsiPropertyName.h>

#include <string_view>

#include <expo-modules-v2/Config.h>
#include <expo-modules-v2/converter/JsiStringCodec.h>
#include <expo-modules-v2/converter/RecordPropertyCache.h>

namespace expo::modules::v2 {
  facebook::jsi::PropNameID propNameFromJString(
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
        if (const facebook::jsi::PropNameID* cached = RecordPropertyCache::get(rt).asciiKey(rt, key)) {
          return facebook::jsi::PropNameID(rt, *cached);
        }
      }
    }
    return facebook::jsi::PropNameID::forString(rt, jsiStringFromJString(rt, env, name));
  }
}
