#include "ExpoViewRegistry.h"

#include <atomic>
#include <exception>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>

#include <kolibri/Ref.h>
#include <kolibri/native_method.h>
#include <kolibri/string_utils.h>
#include <react/fabric/CoreComponentsRegistry.h>

#include <expo-modules-v2/jni/JViewPropsDecoder.h>
#include <expo-modules-v2/utils/Log.h>
#include <expo-modules-v2/views/TreePropsSource.h>

#include "ExpoViewComponentDescriptor.h"
#include "ExpoViewFlavor.h"
#include "FollyTreeAdapter.h"
#include "NativeMapAccess.h"

namespace expo::modules::v2::react::views {
  namespace {
    std::mutex flavorsMutex;
    std::unordered_map<std::string, std::shared_ptr<const ExpoViewFlavor>> flavors;

    /** Returns the view type's codec, which lives as long as the process. */
    const v2::views::ViewPropsCodec* registerView(JNIEnv* env, const jstring jname, jobject decoder) {
      std::string name = kolibri::toStdString(env, jname);

      std::lock_guard lock(flavorsMutex);
      if (const auto existing = flavors.find(name); existing != flavors.end()) {
        return existing->second->codec.get();
      }

      auto flavor = ExpoViewFlavor::makeExpoViewFlavor(
        name,
        std::make_shared<const v2::views::ViewPropsCodec>(env, decoder)
      );
      flavors.emplace(std::move(name), flavor);
      const v2::views::ViewPropsCodec* codec = flavor->codec.get();

      facebook::react::CoreComponentsRegistry::sharedProviderRegistry()
        ->add(
          ExpoViewComponentDescriptor::provider(flavor)
        );
      return codec;
    }

    /** Returned when [map] is not a `ReadableNativeMap` that can be read in place. */
    constexpr jlong kUnreadableMap = -1;

    /**
     * Stages the view's own props that the `ReadableNativeMap` [map] holds, on top of the props of
     * [baseHandle], reading its `folly::dynamic` in place: as `cloneProps` stages a dynamic `RawProps`,
     * and with no copy into Java values. The other keys (base view props, the props handle) are not
     * the view's, so the codec skips them.
     */
    jlong stageNativeMap(const jlong codecPointer, jobject map, const jlong baseHandle) {
      const auto* codec = reinterpret_cast<const v2::views::ViewPropsCodec*>(codecPointer);
      const folly::dynamic* contents = nullptr;
      try {
        contents = nativeMapContents(map);
      } catch (const std::exception&) {
        contents = nullptr;
      }
      if (contents == nullptr) {
        return kUnreadableMap;
      }

      try {
        v2::views::TreePropsSource<FollyTreeAdapter> source(*contents);
        return codec->stage(source, baseHandle).handle;
      } catch (const std::exception& error) {
        // Once: a commit that fails here fails again in every frame of an animation.
        static std::atomic<bool> logged{false};
        if (!logged.exchange(true, std::memory_order_relaxed)) {
          logLine(std::string("View props from a native map were not staged: ") + error.what());
        }
        return 0;
      }
    }
  } // namespace

  void ExpoViewRegistry::registerNatives(JNIEnv* env) {
    JavaClass::registerNatives(env)
      .method(
        "nativeRegister",
        [](JNIEnv* env, jstring name, jobject decoder) -> jlong {
          return reinterpret_cast<jlong>(registerView(env, name, decoder));
        }
      )
      .method(
        "nativeStageNativeMap",
        [](jlong codecPointer, jobject map, jlong baseHandle) -> jlong {
          return stageNativeMap(codecPointer, map, baseHandle);
        }
      )
      .commit();
  }
} // namespace expo::modules::v2::react::views
