#pragma once

#include <jni.h>
#include <jsi/jsi.h>

#include <kolibri/defines.h>

#include <expo-modules-v2/descriptor/ExpectedType.h>
#include <expo-modules-v2/descriptor/FunctionSpec.h>

namespace expo::modules::v2 {
  struct JniMethodCall {
    facebook::jsi::Runtime& rt;
    JNIEnv* env;
    jobject receiver;
    jclass declaringClass;
    jmethodID method;
    const ExpectedType& returnType;
    const jvalue* args;
  };

  /**
   * Calls into Java and converts what it returns. When Java throws, the result is `null` - which
   * few functions return, unlike `undefined` - and the exception stays pending. The function
   * JavaScript called turns it into an error, because a throw from there has the fewest frames to
   * unwind.
   */
  using JniMethodInvoker = facebook::jsi::Value (*)(const JniMethodCall& call);

  using FunctionInvoker = facebook::jsi::Value (*)(
    facebook::jsi::Runtime& rt,
    JNIEnv* env,
    const descriptor::FunctionSpec& spec,
    jobject receiver,
    const facebook::jsi::Value* args,
    size_t count
  );

  /** Whether the [FunctionInvoker] that returned [result] left a Java exception pending. */
  ALWAYS_INLINE bool leftPendingException(JNIEnv* env, const facebook::jsi::Value& result) {
    return result.isNull() && env->ExceptionCheck();
  }

  HIDDEN FunctionInvoker selectStaticObjectInvoker(bool hasBufferedArgs, bool needsLocalFrame);

  HIDDEN FunctionInvoker selectFunctionInvoker(
    const ExpectedType& returnType,
    bool hasBufferedArgs,
    bool needsLocalFrame,
    bool async
  );
} // namespace expo::modules::v2
