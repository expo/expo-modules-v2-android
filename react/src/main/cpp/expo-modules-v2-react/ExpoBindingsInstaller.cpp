#include "ExpoBindingsInstaller.h"

#include <cstdint>

namespace expo::modules::v2::react {
  facebook::jni::local_ref<ExpoBindingsInstaller::jhybriddata> ExpoBindingsInstaller::initHybrid(
    facebook::jni::alias_ref<jclass>) {
    return makeCxxInstance();
  }

  void ExpoBindingsInstaller::bind(facebook::jni::alias_ref<jhybridobject> self) {
    self->cthis()->javaPart_ = facebook::jni::make_global(self);
  }

  std::function<void(facebook::jsi::Runtime& runtime)> ExpoBindingsInstaller::getBindingsInstallFunc() {
    if (!javaPart_) {
      return nullptr;
    }
    return [javaPart = javaPart_](facebook::jsi::Runtime& rt) {
      static const auto onInstall = javaClassStatic()->getMethod<void(jlong)>("onInstall");
      onInstall(javaPart, static_cast<jlong>(reinterpret_cast<intptr_t>(&rt)));
    };
  }

  void ExpoBindingsInstaller::registerNatives() {
    registerHybrid({
      makeNativeMethod("initHybrid", ExpoBindingsInstaller::initHybrid),
      makeNativeMethod("nativeBind", ExpoBindingsInstaller::bind),
    });
  }
} // namespace expo::modules::v2::react
