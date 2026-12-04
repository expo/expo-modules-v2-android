#pragma once

#include <jni.h>
#include <jsi/jsi.h>

#include <expo-modules-v2/descriptor/ExpectedType.h>

namespace expo::modules::v2 {
  facebook::jsi::Value decodeFromJni(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    jobject object,
    const ExpectedType& type
  );

  /**
   * [decodeFromJni] for a value fresh out of a JNI slot: a result, a promise's value, an event's
   * payload. When [type] [decodesAsDynamic][ExpectedType::decodesAsDynamic] and the thread's bridge
   * buffer is free, Kotlin writes the whole value into the buffer with the dynamic codec in one call
   * and it is decoded from there; reading a list or map over JNI costs several calls per element.
   * Anything the codec can't carry takes [decodeFromJni], as before.
   *
   * Not for a value that overflowed the buffer already.
   */
  /** [decodeResultFromJni] for a value whose type [decodesAsDynamic][ExpectedType::decodesAsDynamic]. */
  facebook::jsi::Value decodeDynamicResultFromJni(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    jobject object,
    const ExpectedType& type
  );

  /**
   * [decodeFromJni] for a value fresh out of a JNI slot: a result, a promise's value, an event's
   * payload, a callback's argument. When [type] [decodesAsDynamic][ExpectedType::decodesAsDynamic]
   * and the thread's bridge buffer is free, Kotlin writes the whole value into the buffer with the
   * dynamic codec in one call and it is decoded from there; reading a list or map over JNI costs
   * several calls per element. Anything the codec can't carry takes [decodeFromJni], as before.
   *
   * Not for a value that overflowed the buffer already.
   */
  inline facebook::jsi::Value decodeResultFromJni(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    jobject object,
    const ExpectedType& type
  ) {
    if (object != nullptr && type.decodesAsDynamic()) {
      return decodeDynamicResultFromJni(env, rt, object, type);
    }
    return decodeFromJni(env, rt, object, type);
  }

  facebook::jsi::Value decodeFromJniDynamic(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    jobject object
  );
}
