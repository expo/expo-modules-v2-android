#pragma once

#include <jni.h>

#include <jsi/jsi.h>

namespace expo::modules::v2 {
  /**
   * [name] as a property name of [rt]. A short ASCII name - nearly every one - is copied out with
   * one `GetStringRegion` and comes from the runtime's key cache, instead of turning into a heap
   * `std::string` and then a new JS string the runtime looks up in its identifier table on every
   * access. A copy of the cached name, because whatever runs before it is used - a getter, a setter,
   * decoding the value that goes under it - can evict it. Any other name crosses as UTF-16, so it
   * keeps every character. Null, which a Java map takes as a key, is the empty name.
   */
  [[nodiscard]] facebook::jsi::PropNameID propNameFromJString(
    facebook::jsi::Runtime& rt,
    JNIEnv* env,
    jstring name
  );
}
