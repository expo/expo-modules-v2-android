#include "ExpoViewRegistry.h"

#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>

#include <kolibri/Ref.h>
#include <kolibri/native_method.h>
#include <kolibri/string_utils.h>
#include <react/fabric/CoreComponentsRegistry.h>

#include <expo-modules-v2/jni/JViewPropsDecoder.h>

#include "ExpoViewComponentDescriptor.h"
#include "ExpoViewFlavor.h"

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
  } // namespace

  void ExpoViewRegistry::registerNatives(JNIEnv* env) {
    JavaClass::registerNatives(env)
      .method(
        "nativeRegister",
        [](JNIEnv* env, jstring name, jobject decoder) -> jlong {
          return reinterpret_cast<jlong>(registerView(env, name, decoder));
        }
      )
      .commit();
  }
} // namespace expo::modules::v2::react::views
