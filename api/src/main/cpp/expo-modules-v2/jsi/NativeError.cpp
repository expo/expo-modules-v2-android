#include <expo-modules-v2/jsi/NativeError.h>

#include <utility>

#include <kolibri/string_utils.h>

#include <expo-modules-v2/converter/JsiStringCodec.h>
#include <expo-modules-v2/jni/JThrowableHelper.h>
#include <expo-modules-v2/jsi/RuntimeGlobals.h>

namespace expo::modules::v2 {
  namespace {
    facebook::jsi::Object newError(
      facebook::jsi::Runtime& rt,
      const facebook::jsi::String& message
    ) {
      return RuntimeGlobals::get(rt)
        .errorConstructor()
        .callAsConstructor(rt, message)
        .getObject(rt);
    }
  } // namespace

  facebook::jsi::Object createNativeError(
    facebook::jsi::Runtime& rt,
    const facebook::jsi::String& code,
    const facebook::jsi::String& message
  ) {
    facebook::jsi::Object error = newError(rt, message);
    error.setProperty(rt, "code", code);
    return error;
  }

  facebook::jsi::Object createNativeError(
    facebook::jsi::Runtime& rt,
    JNIEnv* env,
    jstring code,
    jstring message,
    jstring stack
  ) {
    facebook::jsi::Object error = newError(rt, jsiStringFromJString(rt, env, message));
    if (env->GetStringLength(code) != 0) {
      error.setProperty(rt, "code", jsiStringFromJString(rt, env, code));
    }
    if (stack != nullptr) {
      // `stack` is JavaScript's own; the Kotlin trace goes beside it under its own name.
      error.setProperty(rt, "nativeStack", jsiStringFromJString(rt, env, stack));
    }
    return error;
  }

  namespace {
    facebook::jsi::JSError takePendingAsJSError(facebook::jsi::Runtime& rt, JNIEnv* env) {
      const auto details = JThrowableHelper::takePending(env);
      const auto code = static_cast<jstring>(details->code.get());
      const auto message = static_cast<jstring>(details->message.get());
      const auto stack = static_cast<jstring>(details->stack.get());

      // Given its message, the error does not read `message` and `stack` back out of the object.
      // The engine throws the object itself, so JavaScript sees both as usual.
      return {
        facebook::jsi::Value(createNativeError(rt, env, code, message, stack)),
        kolibri::toStdString(env, message),
        std::string{}
      };
    }
  } // namespace

  void throwPendingAsJSError(facebook::jsi::Runtime& rt, JNIEnv* env) {
    // Nothing here has a destructor to run: a frame that does restarts the unwinder.
    throw takePendingAsJSError(rt, env);
  }
}
