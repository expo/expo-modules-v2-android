#pragma once

#include <string_view>

#include <folly/dynamic.h>

#include <expo-modules-v2/converter/encoders/TreeBufferEncode.h>

namespace expo::modules::v2::react::views {
  /**
   * Reads a `folly::dynamic` as the plain-data tree that `TreeBufferEncode.h` encodes. React Native
   * keeps no JS runtime next to the props it builds from `folly::dynamic`, so these are the only
   * props the codec can stage on the UI thread.
   */
  struct FollyTreeAdapter {
    using Value = folly::dynamic;

    static tree::TreeKind kind(const Value& value) {
      switch (value.type()) {
        case folly::dynamic::NULLT: return tree::TreeKind::NUL;
        case folly::dynamic::BOOL: return tree::TreeKind::BOOL;
        case folly::dynamic::INT64:
        case folly::dynamic::DOUBLE: return tree::TreeKind::NUMBER;
        case folly::dynamic::STRING: return tree::TreeKind::STRING;
        case folly::dynamic::ARRAY: return tree::TreeKind::ARRAY;
        case folly::dynamic::OBJECT: return tree::TreeKind::OBJECT;
      }
      return tree::TreeKind::NUL;
    }

    static bool asBool(const Value& value) { return value.getBool(); }

    static double asNumber(const Value& value) {
      return value.isInt() ? static_cast<double>(value.getInt()) : value.getDouble();
    }

    static std::string_view asString(const Value& value) {
      const std::string& string = value.getString();
      return {string.data(), string.size()};
    }

    /** The elements of an array, or the string-keyed entries of an object: what [forEachEntry] visits. */
    static size_t size(const Value& value) {
      if (!value.isObject()) {
        return value.size();
      }
      size_t count = 0;
      for (const auto& entry: value.items()) {
        count += entry.first.isString() ? 1 : 0;
      }
      return count;
    }

    static const Value& at(const Value& array, const size_t index) { return array.at(static_cast<int64_t>(index)); }

    static const Value* find(const Value& object, const std::string_view key) {
      return object.get_ptr(folly::StringPiece(key.data(), key.size()));
    }

    template<typename F>
    static void forEachEntry(const Value& object, F&& visit) {
      for (const auto& entry: object.items()) {
        if (entry.first.isString()) {
          visit(asString(entry.first), entry.second);
        }
      }
    }
  };
} // namespace expo::modules::v2::react::views
