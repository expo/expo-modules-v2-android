#pragma once

#include <jni.h>
#include <jsi/jsi.h>

#include <kolibri/binary/BinaryBuffer.h>

#include <expo-modules-v2/descriptor/ExpectedType.h>

namespace expo::modules::v2 {
  /**
   * [value] as the JNI value of [type]. [claimed] is the thread's bridge buffer when the caller holds
   * its claim and is writing it (the arguments of a call), or null.
   */
  jvalue encodeToJniValue(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Value& value,
    const ExpectedType& type,
    kolibri::binary::BinaryBuffer* claimed = nullptr
  );

  /**
   * [value] as a JNI object of [type].
   *
   * When [type] [encodesAsDynamic][ExpectedType::encodesAsDynamic] and [value] is an array or a plain
   * object of the kind the JNI encoder expects, it is encoded through the bridge buffer with the
   * dynamic codec and Kotlin reads it back in one call, where building it over JNI costs several
   * calls per element: after the bytes of [claimed], or in a buffer claimed here when [claimed] is
   * null. A buffer in use by someone else, or a value that doesn't fit, takes the JNI encoder.
   */
  jobject encodeToJni(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Value& value,
    const ExpectedType& type,
    kolibri::binary::BinaryBuffer* claimed = nullptr
  );

  jobject encodeToJniDynamic(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Value& value
  );
}
