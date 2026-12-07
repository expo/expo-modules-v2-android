#include <expo-modules-v2/views/ViewPropsNatives.h>

#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <expo-modules-v2/jsi/JavaScriptValue.h>
#include <expo-modules-v2/views/StagedViewProps.h>
#include <expo-modules-v2/views/TreePropsSource.h>
#include <expo-modules-v2/views/ViewPropsCodec.h>

namespace expo::modules::v2::views {
  namespace {
    /**
     * Test-only: plain data with the shape of a `folly::dynamic`, which `:api` does not link. What
     * `nativeStageTreeForTesting` stages from, with no JS runtime in the way, as React Native's
     * `RawProps` built from `folly::dynamic` does.
     */
    struct PlainValue {
      tree::TreeKind kind = tree::TreeKind::NUL;
      bool boolean = false;
      double number = 0;
      std::string string;
      std::vector<PlainValue> items;
      std::vector<std::pair<std::string, PlainValue>> entries;
    };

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

    /** `undefined` and `null` are both null, as JSON has no `undefined`. */
    PlainValue plainValueOf(facebook::jsi::Runtime& rt, const facebook::jsi::Value& value) {
      PlainValue plain;
      if (value.isBool()) {
        plain.kind = tree::TreeKind::BOOL;
        plain.boolean = value.getBool();
      } else if (value.isNumber()) {
        plain.kind = tree::TreeKind::NUMBER;
        plain.number = value.getNumber();
      } else if (value.isString()) {
        plain.kind = tree::TreeKind::STRING;
        plain.string = value.getString(rt).utf8(rt);
      } else if (value.isObject()) {
        const facebook::jsi::Object object = value.getObject(rt);
        if (object.isArray(rt)) {
          plain.kind = tree::TreeKind::ARRAY;
          const facebook::jsi::Array array = object.getArray(rt);
          for (size_t i = 0; i < array.size(rt); i++) {
            plain.items.push_back(plainValueOf(rt, array.getValueAtIndex(rt, i)));
          }
        } else {
          plain.kind = tree::TreeKind::OBJECT;
          const facebook::jsi::Array names = object.getPropertyNames(rt);
          for (size_t i = 0; i < names.size(rt); i++) {
            const facebook::jsi::String name = names.getValueAtIndex(rt, i).getString(rt);
            plain.entries.emplace_back(name.utf8(rt), plainValueOf(rt, object.getProperty(rt, name)));
          }
        }
      }
      return plain;
    }
  } // namespace

  void ViewPropsNatives::registerNatives(JNIEnv* env) {
    JavaClass::registerNatives(env)
      .method(
        "nativeCreateCodec",
        [](JNIEnv* env, jobject decoder) -> jlong {
          return reinterpret_cast<jlong>(new ViewPropsCodec(env, decoder));
        }
      )
      .method(
        "nativeDestroyCodec",
        [](jlong pointer) {
          delete reinterpret_cast<ViewPropsCodec*>(pointer);
        }
      )
      // Test-only: stages a props object as `cloneProps` does.
      .method(
        "nativeStageForTesting",
        [](jlong codecPointer, jlong valuePointer, jlong baseHandle) -> jlong {
          const auto* codec = reinterpret_cast<const ViewPropsCodec*>(codecPointer);
          const auto* value = reinterpret_cast<const jsi::JavaScriptValue*>(valuePointer);
          facebook::jsi::Runtime& rt = value->runtime();
          if (!value->value().isObject()) {
            return 0;
          }
          return codec->stage(rt, value->value().getObject(rt), baseHandle).handle;
        }
      )
      // Test-only: stages a props object as `cloneProps` does for `RawProps` built from
      // `folly::dynamic`: the JS value is copied into plain data first, then read without a runtime.
      .method(
        "nativeStageTreeForTesting",
        [](jlong codecPointer, jlong valuePointer, jlong baseHandle) -> jlong {
          const auto* codec = reinterpret_cast<const ViewPropsCodec*>(codecPointer);
          const auto* value = reinterpret_cast<const jsi::JavaScriptValue*>(valuePointer);
          facebook::jsi::Runtime& rt = value->runtime();
          const PlainValue props = plainValueOf(rt, value->value());
          TreePropsSource<PlainAdapter> source(props);
          return codec->stage(source, baseHandle).handle;
        }
      )
      // Test-only: Fabric freed the props that owned [handle].
      .method(
        "nativeReleaseForTesting",
        [](jlong handle) {
          (void)StagedViewProps::adopt(handle);
        }
      )
      .commit();
  }
} // namespace expo::modules::v2::views
