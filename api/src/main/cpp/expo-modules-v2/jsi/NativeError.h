#pragma once

#include <jni.h>
#include <jsi/jsi.h>

#include <kolibri/defines.h>

namespace expo::modules::v2 {
  /** A JavaScript `Error` for a failure on the native side, with [code] as its `code`. */
  facebook::jsi::Object createNativeError(
    facebook::jsi::Runtime& rt,
    const facebook::jsi::String& code,
    const facebook::jsi::String& message
  );

  /**
   * The same for a Kotlin exception, without a `code` when [code] is empty. Its stack, when there is
   * one, goes beside JavaScript's own as `nativeStack`. The texts cross the way every string does,
   * and not as UTF-8: a stack is long.
   */
  facebook::jsi::Object createNativeError(
    facebook::jsi::Runtime& rt,
    JNIEnv* env,
    jstring code,
    jstring message,
    jstring stack
  );

  /**
   * Throws the pending Java exception, which there must be, as a [createNativeError] error that
   * JavaScript catches.
   */
  [[noreturn]] COLD NOINLINE void throwPendingAsJSError(facebook::jsi::Runtime& rt, JNIEnv* env);
}
