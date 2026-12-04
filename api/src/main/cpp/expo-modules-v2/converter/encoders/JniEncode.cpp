#include <expo-modules-v2/converter/encoders/JniEncode.h>

#include <optional>

#include <expo-modules-v2/converter/encoders/BufferEncode.h>
#include <expo-modules-v2/converter/encoders/EncodeCommon.h>
#include <expo-modules-v2/jni/JTrampoline.h>
#include <expo-modules-v2/converter/JsiStringCodec.h>
#include <expo-modules-v2/converter/encoders/JniEncoder.h>
#include <expo-modules-v2/jsi/JavaScriptValue.h>
#include <expo-modules-v2/utils/Throw.h>
#include <kolibri/array.h>
#include <kolibri/box.h>
#include <kolibri/class.h>

namespace expo::modules::v2 {
  namespace {
    /** Whether the JNI encoder of a dynamic [kind] takes [object] the way the dynamic codec does. */
    bool fitsDynamicShape(facebook::jsi::Runtime& rt, const facebook::jsi::Object& object, const CppType kind) {
      switch (kind) {
        case CppType::LIST:
          return object.isArray(rt);
        case CppType::MAP:
          // The map encoder reads any object's own properties; the codec turns these into a list,
          // a byte array or an error.
          return !object.isArray(rt) && !object.isFunction(rt) && !object.isArrayBuffer(rt);
        default:
          return true;
      }
    }

    /** [value] through the buffer, or null when it is in use by someone else or the value doesn't fit. */
    jobject encodeThroughBuffer(
      JNIEnv* env,
      facebook::jsi::Runtime& rt,
      const facebook::jsi::Value& value,
      kolibri::binary::BinaryBuffer* claimed
    ) {
      std::optional<kolibri::binary::BinaryBuffer::Claim> claim;
      kolibri::binary::BinaryBuffer* out = claimed;
      if (out == nullptr) {
        claim.emplace();
        if (!*claim) {
          return nullptr;
        }
        out = &claim->buffer();
        out->clear();
      }

      // Whatever happens, the caller's bytes end where they did.
      struct Restore {
        kolibri::binary::BinaryBuffer& buffer;
        size_t size;

        ~Restore() { buffer.setSize(size); }
      } restore{.buffer = *out, .size = out->size()};

      try {
        encodeToBufferDynamic(rt, value, *out);
      } catch (const kolibri::binary::BufferOverflow&) {
        return nullptr;
      }
      return JTrampoline::readDynamic(
        env,
        static_cast<jint>(restore.size),
        static_cast<jint>(out->size() - restore.size)
      ).release();
    }
  } // namespace

  jvalue encodeToJniValue(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Value& value,
    const ExpectedType& type,
    kolibri::binary::BinaryBuffer* claimed
  ) {
    jvalue out;

    if (type.isPrimitive()) {
      switch (type.kind()) {
        case CppType::BOOLEAN:
          out.z = boolOf(value) != 0;
          return out;
        case CppType::INT:
          out.i = static_cast<int32_t>(numberOf(value));
          return out;
        case CppType::LONG:
          out.j = static_cast<int64_t>(numberOf(value));
          return out;
        case CppType::FLOAT:
          out.f = static_cast<float>(numberOf(value));
          return out;
        case CppType::DOUBLE:
          out.d = numberOf(value);
          return out;
        default:
          break;
      }
    }

    out.l = encodeToJni(env, rt, value, type, claimed);
    return out;
  }

  jobject encodeToJni(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Value& value,
    const ExpectedType& type,
    kolibri::binary::BinaryBuffer* claimed
  ) {
    const CppType kind = type.kind();

    if (kind == CppType::JS_VALUE) {
      return jsi::JavaScriptValue::create(env, &rt, facebook::jsi::Value(rt, value));
    }

    if (value.isUndefined() || value.isNull()) {
      if (type.nullable()) [[likely]] {
        return nullptr;
      }
      throwNullInNonNullable(type);
    }

    if (type.encodesAsDynamic() && value.isObject()
      && fitsDynamicShape(rt, value.getObject(rt), type.kind())) {
      if (const jobject encoded = encodeThroughBuffer(env, rt, value, claimed)) {
        return encoded;
      }
    }

    return type.visit<jobject>(
      JniEncoder{
        .env = env,
        .rt = rt,
        .value = value
      }
    );
  }

  jobject encodeToJniDynamic(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    const facebook::jsi::Value& value
  ) {
    if (value.isUndefined() || value.isNull()) {
      return nullptr;
    }

    if (value.isBool()) {
      return kolibri::JBoolean::valueOf(env, static_cast<jboolean>(value.getBool())).release();
    }

    if (value.isNumber()) {
      return kolibri::JDouble::valueOf(env, value.getNumber()).release();
    }

    if (value.isString()) {
      return jstringFromJsiString(env, rt, value.getString(rt));
    }

    if (value.isObject()) {
      facebook::jsi::Object object = value.getObject(rt);
      if (object.isArray(rt)) {
        const facebook::jsi::Array array = std::move(object).getArray(rt);
        const size_t size = array.size(rt);
        const jobject list = kolibri::JArrayList::constructor.createRaw(env, static_cast<jint>(size));

        for (size_t i = 0; i < size; i++) {
          const jobject element = encodeToJniDynamic(env, rt, array.getValueAtIndex(rt, i));
          kolibri::JArrayList::add(env, list, element);
          env->DeleteLocalRef(element);
        }
        return list;
      }

      if (object.isFunction(rt)) {
        throwConversionError({"Cannot convert a JS function to a Java value"}); // TODO: callbacks
      }

      if (object.isArrayBuffer(rt)) {
        const facebook::jsi::ArrayBuffer arrayBuffer = std::move(object).getArrayBuffer(rt);
        return kolibri::JByteArray::create(env, {
          reinterpret_cast<const jbyte*>(arrayBuffer.data(rt)),
          arrayBuffer.size(rt)
        }).release();
      }

      const facebook::jsi::Array names = object.getPropertyNames(rt);
      const size_t size = names.size(rt);
      const jobject map = kolibri::JHashMap::constructor.createRaw(env);
      for (size_t i = 0; i < size; i++) {
        facebook::jsi::String key = names.getValueAtIndex(rt, i).getString(rt);
        const jobject element = encodeToJniDynamic(env, rt, object.getProperty(rt, key));
        const kolibri::Ref<> javaKey = kolibri::Ref<>::adopt(env, jstringFromJsiString(env, rt, key));
        kolibri::JHashMap::put(env, map, javaKey.get(), element);
        env->DeleteLocalRef(element);
      }
      return map;
    }

    throwConversionError({"Cannot convert this JS value to a Java value"});
  }
} // namespace expo::modules::v2
