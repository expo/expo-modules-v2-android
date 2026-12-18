#include <expo-modules-v2/views/ViewPropsNatives.h>

#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <expo-modules-v2/jsi/JavaScriptValue.h>
#include <expo-modules-v2/views/PlainTree.h>
#include <expo-modules-v2/views/StagedViewProps.h>
#include <expo-modules-v2/views/TreePropsSource.h>
#include <expo-modules-v2/views/ViewPropsCodec.h>
#include <kolibri/string_utils.h>

namespace expo::modules::v2::views {
  namespace {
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
      // Stages props that come as Java values, as React Native's Java layer delivers them: the
      // C++ Animated driver's direct updates, and the values it merges into the raw props after
      // `cloneProps`. Runs on the UI thread, with no JS runtime.
      .method(
        "nativeStageValues",
        [](JNIEnv* env, jlong codecPointer, jobjectArray names, jobjectArray values, jlong baseHandle) -> jlong {
          const auto* codec = reinterpret_cast<const ViewPropsCodec*>(codecPointer);
          PlainValue props;
          props.kind = tree::TreeKind::OBJECT;
          const jsize count = env->GetArrayLength(names);
          props.entries.reserve(static_cast<size_t>(count));
          for (jsize i = 0; i < count; i++) {
            const auto name = static_cast<jstring>(env->GetObjectArrayElement(names, i));
            const jobject value = env->GetObjectArrayElement(values, i);
            props.entries.emplace_back(kolibri::toStdString(env, name), plainValueOfJava(env, value));
            env->DeleteLocalRef(value);
            env->DeleteLocalRef(name);
          }
          TreePropsSource<PlainAdapter> source(props);
          return codec->stage(source, baseHandle).handle;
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
