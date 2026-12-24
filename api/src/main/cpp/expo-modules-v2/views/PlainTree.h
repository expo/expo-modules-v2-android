#pragma once

#include <jni.h>

#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <expo-modules-v2/converter/encoders/TreeBufferEncode.h>

namespace expo::modules::v2::views {
  /**
   * Plain data with the shape of a `folly::dynamic`, which `:api` does not link: what props are
   * staged from when they come as Java values (see [plainValueOfJava]), with no JS runtime in the way.
   */
  struct PlainValue {
    tree::TreeKind kind = tree::TreeKind::NUL;
    bool boolean = false;
    double number = 0;
    std::string string;
    std::vector<PlainValue> items;
    std::vector<std::pair<std::string, PlainValue>> entries;
  };

  /** The `Adapter` of `TreeBufferEncode.h` over a [PlainValue]. */
  struct PlainAdapter {
    using Value = PlainValue;

    static tree::TreeKind kind(const Value& value) { return value.kind; }

    static bool asBool(const Value& value) { return value.boolean; }

    static double asNumber(const Value& value) { return value.number; }

    static std::string_view asString(const Value& value) { return value.string; }

    static size_t size(const Value& value) {
      return value.kind == tree::TreeKind::OBJECT ? value.entries.size() : value.items.size();
    }

    static const Value& at(const Value& array, const size_t index) { return array.items[index]; }

    static const Value* find(const Value& object, const std::string_view key) {
      for (const auto& [name, entry]: object.entries) {
        if (name == key) {
          return &entry;
        }
      }
      return nullptr;
    }

    template<typename F>
    static void forEachEntry(const Value& object, F&& visit) {
      for (const auto& [name, entry]: object.entries) {
        visit(std::string_view(name), entry);
      }
    }
  };

  /**
   * Copies a Java value, as React Native's Java layer holds props (`ReadableMap.toHashMap()`), into
   * plain data: null, `Boolean`, `Double`, `Integer`, `Long`, `Float`, `String`, `java.util.List` and
   * `java.util.Map` with string keys. Any other object is null, which a prop takes as a reset.
   */
  PlainValue plainValueOfJava(JNIEnv* env, jobject value);
} // namespace expo::modules::v2::views
