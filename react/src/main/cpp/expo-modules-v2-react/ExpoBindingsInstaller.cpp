#include "ExpoBindingsInstaller.h"

#include <cstdint>
#include <memory>
#include <string>
#include <unordered_set>

#include <expo-modules-v2/utils/Log.h>

namespace expo::modules::v2::react {
  namespace {
    /**
     * Names React Native's JavaScript may ask for that no Java module ever served on Android: the C++
     * TurboModules, and iOS- or legacy-only names whose absence the JavaScript handles. Asking for one
     * of them is not a gap in the replacement, so it is not reported.
     */
    bool isKnownNonJavaModule(const std::string& name) {
      static const std::unordered_set<std::string> names = {
        // C++ TurboModules (DefaultTurboModules.cpp)
        "NativeReactNativeFeatureFlagsCxx", "NativeMicrotasksCxx", "NativeIdleCallbacksCxx",
        "NativeDOMCxx", "NativePerformanceCxx", "NativeIntersectionObserverCxx",
        "NativeMutationObserverCxx", "NativeResizeObserverCxx", "NativeViewTransitionCxx",
        // No Android module in React Native 0.88
        "FrameRateLogger", "KeyboardObserver", "AlertManager", "LinkingManager", "AccessibilityManager",
        "ActionSheetManager", "RedBox", "SettingsManager", "PushNotificationManager",
        "ImageEditingManager", "NativeAnimatedTurboModule", "SegmentFetcher", "Timing", "UIManager",
        "PlatformConstantsIOS", "StatusBarManagerIOS",
      };
      return names.contains(name);
    }

    /** MUST match `DeviceEventEmitterModule.NAME`. */
    constexpr const char* kDeviceEventEmitterModule = "ExpoRNDeviceEventEmitter";

    /**
     * Forwards the events of `DeviceEventEmitterModule` to React Native's `RCTDeviceEventEmitter`.
     * That emitter exists once the bundle loads its module; an event before then has no listener in
     * React Native either.
     */
    void installDeviceEventForwarding(facebook::jsi::Runtime& rt) {
      static const std::string source = std::string(R"JS((function (g) {
  var m = g.expo && g.expo.modules && g.expo.modules[')JS") + kDeviceEventEmitterModule + R"JS('];
  if (!m) return;
  m.addListener('deviceEvent', function (e) {
    var emitter = g.__rctDeviceEventEmitter;
    if (emitter) emitter.emit(e.name, e.payload);
  });
})(globalThis);)JS";
      rt.evaluateJavaScript(std::make_shared<facebook::jsi::StringBuffer>(source), "expo-rn-device-events.js");
    }

    void installTurboModuleProxy(facebook::jsi::Runtime& rt) {
      facebook::jsi::Object expo = rt.global().getPropertyAsObject(rt, "expo");
      auto modules = std::make_shared<facebook::jsi::Object>(expo.getPropertyAsObject(rt, "modules"));

      rt.global().setProperty(
        rt,
        "__turboModuleProxy",
        facebook::jsi::Function::createFromHostFunction(
          rt,
          facebook::jsi::PropNameID::forAscii(rt, "__turboModuleProxy"),
          1,
          [modules](
          facebook::jsi::Runtime& rt,
          const facebook::jsi::Value&,
          const facebook::jsi::Value* args,
          size_t count
        ) -> facebook::jsi::Value {
            if (count < 1 || !args[0].isString()) {
              throw facebook::jsi::JSError(rt, "__turboModuleProxy must be called with a module name");
            }
            const facebook::jsi::String jsName = args[0].getString(rt);
            facebook::jsi::Value module = modules->getProperty(rt, facebook::jsi::PropNameID::forString(rt, jsName));
            if (module.isUndefined() || module.isNull()) {
              const std::string name = jsName.utf8(rt);
              if (!isKnownNonJavaModule(name)) {
                logLine("EXPO-RN: no Expo module serves '" + name + "'; React Native's proxy is asked instead");
              }
              return facebook::jsi::Value::undefined();
            }
            return module;
          }
        )
      );
    }
  } // namespace

  facebook::jni::local_ref<ExpoBindingsInstaller::jhybriddata> ExpoBindingsInstaller::initHybrid(
    facebook::jni::alias_ref<jclass>) {
    return makeCxxInstance();
  }

  void ExpoBindingsInstaller::bind(facebook::jni::alias_ref<jhybridobject> self, const jboolean serveReactNativeModules) {
    self->cthis()->javaPart_ = facebook::jni::make_global(self);
    self->cthis()->serveReactNativeModules_ = serveReactNativeModules != JNI_FALSE;
  }

  std::function<void(facebook::jsi::Runtime& runtime)> ExpoBindingsInstaller::getBindingsInstallFunc() {
    if (!javaPart_) {
      return nullptr;
    }
    return [javaPart = javaPart_, serve = serveReactNativeModules_](facebook::jsi::Runtime& rt) {
      static const auto onInstall = javaClassStatic()->getMethod<void(jlong)>("onInstall");
      onInstall(javaPart, static_cast<jlong>(reinterpret_cast<intptr_t>(&rt)));
      if (serve) {
        installTurboModuleProxy(rt);
        installDeviceEventForwarding(rt);
      }
    };
  }

  void ExpoBindingsInstaller::registerNatives() {
    registerHybrid({
      makeNativeMethod("initHybrid", ExpoBindingsInstaller::initHybrid),
      makeNativeMethod("nativeBind", ExpoBindingsInstaller::bind),
    });
  }
} // namespace expo::modules::v2::react
