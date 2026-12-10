#pragma once

#include <cstddef>
#include <functional>
#include <string_view>

#include <jni.h>

#include <kolibri/binary/BinaryBuffer.h>

#include <expo-modules-v2/descriptor/ExpectedType.h>

namespace expo::modules::v2::views {
  /**
   * The props object of one commit, for a source that has no JavaScript runtime: what React Native
   * builds a `RawProps` from `folly::dynamic` out of (Reanimated, `setNativeProps`, animations), on
   * a thread that may not be the JS thread. `ViewPropsCodec::stage` reads it by prop index.
   *
   * [load] makes one prop current; the other methods read the current prop. A prop that doesn't
   * convert throws a `ConversionError`, which fails that prop alone.
   */
  class PropsSource {
  public:
    virtual ~PropsSource() = default;

    /** Calls [visit] with the name of every key of the props object. */
    virtual void forEachKey(const std::function<void(std::string_view)>& visit) const = 0;

    /** Makes the prop [name] current. Returns false when its value is null (a reset). */
    virtual bool load(std::string_view name) = 0;

    virtual bool boolean() = 0;

    virtual double number() = 0;

    /** Writes the current prop in the binary format of its Kotlin converter. */
    virtual void encodeBuffered(const ExpectedType& type, kolibri::binary::BinaryBuffer& out) = 0;

    /** The current prop as a JNI object, for the slow mode and the object wire. */
    virtual jobject encodeObject(JNIEnv* env, const ExpectedType& type) = 0;
  };
} // namespace expo::modules::v2::views
