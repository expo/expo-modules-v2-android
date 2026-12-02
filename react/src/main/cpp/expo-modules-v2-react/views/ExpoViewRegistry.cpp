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
    /**
     * Every flavor ever registered, by component name. Never freed: Fabric uses the address of a
     * flavor's name as the component handle, and registries outlive a reload.
     */
    std::mutex flavorsMutex;
    std::unordered_map<std::string, std::shared_ptr<const ExpoViewFlavor>> flavors;

    void registerView(JNIEnv* env, const jstring jname, jobject decoder) {
      std::string name = kolibri::toStdString(env, jname);

      std::lock_guard lock(flavorsMutex);
      if (flavors.contains(name)) {
        return;
      }

      auto flavor = ExpoViewFlavor::makeExpoViewFlavor(
        name,
        std::make_shared<const ViewPropsCodec>(kolibri::UnownedRef<JViewPropsDecoder>(decoder)->encodeSpec(env))
      );
      flavors.emplace(std::move(name), flavor);

      facebook::react::CoreComponentsRegistry::sharedProviderRegistry()
        ->add(
          ExpoViewComponentDescriptor::provider(flavor)
        );
    }
  } // namespace

  void ExpoViewRegistry::registerNatives(JNIEnv* env) {
    JavaClass::registerNatives(env)
      .method(
        "nativeRegister",
        [](JNIEnv* env, jstring name, jobject decoder) {
          registerView(env, name, decoder);
        }
      )
      .commit();
  }
} // namespace expo::modules::v2::react::views
