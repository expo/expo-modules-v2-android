#include <expo-modules-v2/converter/decoders/JniDecode.h>

#include <optional>

#include <kolibri/binary/BinaryBuffer.h>

#include <expo-modules-v2/converter/decoders/BufferDecode.h>
#include <expo-modules-v2/jni/JDynamicTypes.h>
#include <expo-modules-v2/jni/JTrampoline.h>
#include <expo-modules-v2/converter/decoders/DynamicJniDecoder.h>
#include <expo-modules-v2/converter/decoders/JniDecoder.h>

namespace expo::modules::v2 {
  facebook::jsi::Value decodeFromJni(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    jobject object,
    const ExpectedType& type
  ) {
    if (object == nullptr) {
      return facebook::jsi::Value::null();
    }

    return type.visit<facebook::jsi::Value>(
      JniDecoder{.env = env, .rt = rt, .object = object}
    );
  }

  namespace {
    /** [object] through the buffer, or nullopt when the buffer is in use or can't carry it. */
    std::optional<facebook::jsi::Value> decodeThroughBuffer(
      JNIEnv* env,
      facebook::jsi::Runtime& rt,
      jobject object
    ) {
      const kolibri::binary::BinaryBuffer::Claim claim;
      if (!claim) {
        return std::nullopt;
      }
      const jint written = JTrampoline::writeDynamic(env, object);
      if (written < 0) {
        return std::nullopt;
      }
      const uint8_t* data = claim.buffer().data();
      kolibri::binary::Reader reader{.position = data, .end = data + static_cast<size_t>(written)};
      return decodeFromBufferDynamic(rt, reader);
    }
  } // namespace

  facebook::jsi::Value decodeDynamicResultFromJni(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    jobject object,
    const ExpectedType& type
  ) {
    if (std::optional<facebook::jsi::Value> value = decodeThroughBuffer(env, rt, object)) {
      return std::move(*value);
    }
    return decodeFromJni(env, rt, object, type);
  }

  facebook::jsi::Value decodeFromJniDynamic(
    JNIEnv* env,
    facebook::jsi::Runtime& rt,
    jobject object
  ) {
    if (object == nullptr) {
      return facebook::jsi::Value::null();
    }

    const CppType kind = JDynamicTypes::kindOf(env, object);
    const DynamicJniDecoder dynamic{.env = env, .rt = rt, .object = object};
    switch (kind) {
      case CppType::STRING: return dynamic.operator()<CppType::STRING>();
      case CppType::LIST: return dynamic.operator()<CppType::LIST>();
      case CppType::MAP: return dynamic.operator()<CppType::MAP>();
      case CppType::RECORD: return dynamic.operator()<CppType::RECORD>();
      case CppType::ANY: throwUnknown(kind);
      default:
        return visitLeafKind<facebook::jsi::Value>(
          kind,
          JniDecoder{.env = env, .rt = rt, .object = object}
        );
    }
  }
} // namespace expo::modules::v2
