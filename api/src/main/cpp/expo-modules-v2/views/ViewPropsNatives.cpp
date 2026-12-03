#include <expo-modules-v2/views/ViewPropsNatives.h>

#include <expo-modules-v2/jsi/JavaScriptValue.h>
#include <expo-modules-v2/views/StagedViewProps.h>
#include <expo-modules-v2/views/ViewPropsCodec.h>
#include <expo-modules-v2/views/ViewPropsQueue.h>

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
      // Test-only: stages a props object as `cloneProps` does. With [wait], returns once Kotlin has
      // the props.
      .method(
        "nativeStageForTesting",
        [](jlong codecPointer, jlong valuePointer, jlong baseHandle, jboolean wait) -> jlong {
          const auto* codec = reinterpret_cast<const ViewPropsCodec*>(codecPointer);
          const auto* value = reinterpret_cast<const jsi::JavaScriptValue*>(valuePointer);
          facebook::jsi::Runtime& rt = value->runtime();
          if (!value->value().isObject()) {
            return 0;
          }
          const int64_t handle = codec->stage(rt, value->value().getObject(rt), baseHandle).handle;
          if (wait) {
            ViewPropsQueue::shared().flush();
          }
          return handle;
        }
      )
      // Test-only: Fabric freed the props that owned [handle].
      .method(
        "nativeReleaseForTesting",
        [](jlong handle) {
          (void)StagedViewProps::adopt(handle);
        }
      )
      // Test-only: see `ViewPropsQueue`.
      .method(
        "nativeFlushForTesting",
        [] {
          ViewPropsQueue::shared().flush();
        }
      )
      .method(
        "nativeSetPausedForTesting",
        [](jboolean paused) {
          ViewPropsQueue::shared().setPausedForTesting(paused);
        }
      )
      .commit();
  }
} // namespace expo::modules::v2::views
