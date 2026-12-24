#pragma once

#include <string_view>
#include <vector>

#include <jni.h>

#include <kolibri/array.h>
#include <kolibri/box.h>
#include <kolibri/class.h>

#include <expo-modules-v2/converter/encoders/TreeBufferEncode.h>

/**
 * `encodeToJni` for a tree of plain data (see `TreeBufferEncode.h`): the values that cross as JNI
 * objects rather than in the bridge buffer. The compiler plugin never buffers a primitive array
 * (`prefersBuffer` is false for it), nor `Any`, so a `FloatArray?` view prop such as a gradient's
 * `locations` crosses this way. Supported: boxed scalars, `String`, `IntArray`, `LongArray`,
 * `FloatArray`, `DoubleArray`, `BooleanArray`, and `Any`. Everything else throws a `ConversionError`.
 */
namespace expo::modules::v2::tree {
  namespace detail {
    template<typename A, typename Element, typename TakeOne>
    jobject encodePrimitiveArray(JNIEnv* env, const Value<A>& value, TakeOne&& takeOne) {
      requireArray<A>(value);
      const size_t size = A::size(value);
      return kolibri::JArray<Element>::createRaw(env, static_cast<jsize>(size), [&](const jsize index) -> Element {
        return takeOne(A::at(value, static_cast<size_t>(index)));
      });
    }

    inline jobject newJavaString(JNIEnv* env, const std::string_view text) {
      std::vector<jchar> units;
      units.reserve(text.size());
      forEachUtf16Unit(text, [&](const char16_t unit) { units.push_back(static_cast<jchar>(unit)); });
      return env->NewString(units.data(), static_cast<jsize>(units.size()));
    }

    /** `encodeToJniDynamic`: Boolean, Double, String, ArrayList and HashMap; null is null. */
    template<typename A>
    jobject encodeAnyToJni(JNIEnv* env, const Value<A>& value) {
      switch (A::kind(value)) {
        case TreeKind::NUL:
          return nullptr;
        case TreeKind::BOOL:
          return kolibri::JBoolean::valueOf(env, static_cast<jboolean>(A::asBool(value))).release();
        case TreeKind::NUMBER:
          return kolibri::JDouble::valueOf(env, A::asNumber(value)).release();
        case TreeKind::STRING:
          return newJavaString(env, A::asString(value));
        case TreeKind::ARRAY: {
          const size_t size = A::size(value);
          const jobject list = kolibri::JArrayList::constructor.createRaw(env, static_cast<jint>(size));
          for (size_t i = 0; i < size; i++) {
            const jobject element = encodeAnyToJni<A>(env, A::at(value, i));
            kolibri::JArrayList::add(env, list, element);
            env->DeleteLocalRef(element);
          }
          return list;
        }
        case TreeKind::OBJECT: {
          const jobject map = kolibri::JHashMap::constructor.createRaw(env);
          A::forEachEntry(value, [&](const std::string_view key, const Value<A>& entry) {
            const jobject element = encodeAnyToJni<A>(env, entry);
            const kolibri::Ref<> javaKey = kolibri::Ref<>::adopt(env, newJavaString(env, key));
            kolibri::JHashMap::put(env, map, javaKey.get(), element);
            env->DeleteLocalRef(element);
          });
          return map;
        }
      }
      return nullptr;
    }

    template<typename A>
    struct JniEncoder {
      JNIEnv* env;
      const Value<A>& value;

      template<CppType K>
      jobject operator()() const {
        if constexpr (K == CppType::INT) {
          return kolibri::JInteger::valueOf(env, static_cast<jint>(numberOf<A>(value))).release();
        } else if constexpr (K == CppType::LONG) {
          return kolibri::JLong::valueOf(env, static_cast<jlong>(numberOf<A>(value))).release();
        } else if constexpr (K == CppType::FLOAT) {
          return kolibri::JFloat::valueOf(env, static_cast<jfloat>(numberOf<A>(value))).release();
        } else if constexpr (K == CppType::DOUBLE) {
          return kolibri::JDouble::valueOf(env, numberOf<A>(value)).release();
        } else if constexpr (K == CppType::BOOLEAN) {
          return kolibri::JBoolean::valueOf(env, static_cast<jboolean>(boolOf<A>(value))).release();
        } else if constexpr (K == CppType::STRING) {
          if (A::kind(value) != TreeKind::STRING) [[unlikely]] {
            mismatch(A::kind(value), "a string");
          }
          return newJavaString(env, A::asString(value));
        } else if constexpr (K == CppType::INT_ARRAY) {
          return encodePrimitiveArray<A, jint>(env, value, [](const Value<A>& v) {
            return static_cast<jint>(numberOf<A>(v));
          });
        } else if constexpr (K == CppType::LONG_ARRAY) {
          return encodePrimitiveArray<A, jlong>(env, value, [](const Value<A>& v) {
            return static_cast<jlong>(numberOf<A>(v));
          });
        } else if constexpr (K == CppType::FLOAT_ARRAY) {
          return encodePrimitiveArray<A, jfloat>(env, value, [](const Value<A>& v) {
            return static_cast<jfloat>(numberOf<A>(v));
          });
        } else if constexpr (K == CppType::DOUBLE_ARRAY) {
          return encodePrimitiveArray<A, jdouble>(env, value, [](const Value<A>& v) { return numberOf<A>(v); });
        } else if constexpr (K == CppType::BOOLEAN_ARRAY) {
          return encodePrimitiveArray<A, jboolean>(env, value, [](const Value<A>& v) {
            return static_cast<jboolean>(boolOf<A>(v));
          });
        } else if constexpr (K == CppType::ANY) {
          return encodeAnyToJni<A>(env, value);
        } else if constexpr (K == CppType::BYTE_ARRAY) {
          throwConversionError({"A ByteArray needs an ArrayBuffer, which props from folly::dynamic cannot hold"});
        } else {
          throwConversionError({"This type needs a JavaScript runtime, which props from folly::dynamic don't have"});
        }
      }

      template<typename Shape>
      jobject operator()(const Shape&) const {
        throwConversionError({
          "A list, map, tuple, record, union, shared object or function that crosses as a JNI object "
          "needs a JavaScript runtime, which props from folly::dynamic don't have"
        });
      }
    };
  } // namespace detail

  /**
   * [value] as a JNI object of [type]. A null value is a null object when [type] is nullable (a null
   * prop is a reset before it gets here). Throws a `ConversionError` for what a tree cannot make.
   */
  template<typename A>
  jobject encodeTreeToJni(JNIEnv* env, const typename A::Value& value, const ExpectedType& type) {
    if (A::kind(value) == TreeKind::NUL) {
      if (type.nullable()) {
        return nullptr;
      }
      throwConversionError({"Cannot convert null/undefined into a non-nullable ", type.kotlinType(), " slot"});
    }
    return type.visit<jobject>(detail::JniEncoder<A>{env, value});
  }
} // namespace expo::modules::v2::tree
