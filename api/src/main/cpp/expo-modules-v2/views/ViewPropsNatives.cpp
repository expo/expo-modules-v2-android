#include <expo-modules-v2/views/ViewPropsNatives.h>

#include <expo-modules-v2/jsi/JavaScriptValue.h>
#include <expo-modules-v2/views/StagedViewProps.h>
#include <expo-modules-v2/views/ViewPropsBatch.h>
#include <expo-modules-v2/views/ViewPropsCodec.h>

namespace expo::modules::v2::views {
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
      // Test-only: stages a props object as `cloneProps` does, in the thread's batch when [batch].
      .method(
        "nativeStageForTesting",
        [](jlong codecPointer, jlong valuePointer, jlong baseHandle, jboolean batch) -> jlong {
          const auto* codec = reinterpret_cast<const ViewPropsCodec*>(codecPointer);
          const auto* value = reinterpret_cast<const jsi::JavaScriptValue*>(valuePointer);
          facebook::jsi::Runtime& rt = value->runtime();
          if (!value->value().isObject()) {
            return 0;
          }
          const ViewPropsCodec::StageOptions options{.batch = batch != JNI_FALSE};
          return codec->stage(rt, value->value().getObject(rt), baseHandle, options).handle;
        }
      )
      // Test-only: what the commit hook does before a commit mounts.
      .method(
        "nativeFlushForTesting",
        [] {
          flushPendingViewProps();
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
