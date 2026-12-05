#pragma once

#include <functional>

#include <fbjni/fbjni.h>
#include <jsi/jsi.h>

namespace facebook::react {
  // React Native's `react/runtime/BindingsInstaller.h` and `react/runtime/jni/JBindingsInstaller.h`,
  // which its prefab does not ship. Declared here with the same layout: `JReactInstance` reaches an
  // installer through `JBindingsInstaller::cthis()` and calls the virtual below on it.
  class BindingsInstaller {
  public:
    virtual std::function<void(jsi::Runtime& runtime)> getBindingsInstallFunc() {
      return nullptr;
    }
  };

  class JBindingsInstaller : public jni::HybridClass<JBindingsInstaller>, public BindingsInstaller {
  public:
    static constexpr auto kJavaDescriptor = "Lcom/facebook/react/runtime/BindingsInstaller;";

    ~JBindingsInstaller() {}

  private:
    friend HybridBase;
  };
} // namespace facebook::react

namespace expo::modules::v2::react {
  /**
   * The `BindingsInstaller` an app hands React Native's `ReactHostDelegate`. React Native runs its
   * install function on the JS thread once the runtime exists and before the bundle is evaluated.
   * It calls `ExpoBindingsInstaller.onInstall(runtimePointer)` in Kotlin, which attaches the
   * Expo Modules v2 runtime.
   */
  class ExpoBindingsInstaller
    : public facebook::jni::HybridClass<ExpoBindingsInstaller, facebook::react::JBindingsInstaller> {
  public:
    static constexpr auto kJavaDescriptor = "Lio/github/expo/modules/v2/react/ExpoBindingsInstaller;";

    static void registerNatives();

    std::function<void(facebook::jsi::Runtime& runtime)> getBindingsInstallFunc() override;

  private:
    friend HybridBase;

    ExpoBindingsInstaller() = default;

    /** Static: the Kotlin constructor passes the hybrid data to its superclass before `this` exists. */
    static facebook::jni::local_ref<jhybriddata> initHybrid(facebook::jni::alias_ref<jclass>);

    /** Called by the Kotlin object once constructed, so the install function can call back into it. */
    static void bind(facebook::jni::alias_ref<jhybridobject> self);

    // The Kotlin object owns this one through its hybrid data, and this one keeps it alive in turn: an
    // installer lives as long as its React host, which is the process.
    facebook::jni::global_ref<jhybridobject> javaPart_;
  };
} // namespace expo::modules::v2::react
