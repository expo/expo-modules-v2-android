#include <expo-modules-v2/converter/decoders/BufferDecoder.h>

#include <memory>

#include <expo-jsi/ByteArrayBuffer.h>

#include <expo-modules-v2/converter/decoders/BufferDecode.h>
#include <expo-modules-v2/converter/JsiBuilders.h>
#include <expo-modules-v2/converter/PropNameIDCache.h>
#include <expo-modules-v2/unions/UnionDispatch.h>

#include <kolibri/binary/BinaryString.h>

namespace expo::modules::v2 {
  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::INT>() const {
    return facebook::jsi::Value(static_cast<double>(in.read<int32_t>()));
  }

  // Note: int64 values above 2^53 lose precision; revisit with BigInt support.
  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::LONG>() const {
    return facebook::jsi::Value(static_cast<double>(in.read<int64_t>()));
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::FLOAT>() const {
    return facebook::jsi::Value(in.read<float>());
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::DOUBLE>() const {
    return facebook::jsi::Value(in.read<double>());
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::BOOLEAN>() const {
    return facebook::jsi::Value(in.read<uint8_t>() != 0);
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::UNIT>() const {
    return facebook::jsi::Value::undefined();
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::STRING>() const {
    return readAdaptiveString(
      in,
      [&](const char* bytes, const size_t length) {
        return facebook::jsi::String::createFromAscii(rt, bytes, length);
      },
      [&](const char16_t* units, const size_t count) {
        return facebook::jsi::String::createFromUtf16(rt, units, count);
      }
    );
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::BOOLEAN_ARRAY>() const {
    const size_t count = in.readCount();
    return buildJsArray(rt, count, [&](size_t) {
      return facebook::jsi::Value(in.read<uint8_t>() != 0);
    });
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::INT_ARRAY>() const {
    const size_t count = in.readCount();
    return buildJsArray(rt, count, [&](size_t) {
      return facebook::jsi::Value(static_cast<double>(in.read<int32_t>()));
    });
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::LONG_ARRAY>() const {
    const size_t count = in.readCount();
    return buildJsArray(rt, count, [&](size_t) {
      return facebook::jsi::Value(static_cast<double>(in.read<int64_t>()));
    });
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::FLOAT_ARRAY>() const {
    const size_t count = in.readCount();
    return buildJsArray(rt, count, [&](size_t) {
      return facebook::jsi::Value(in.read<float>());
    });
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::DOUBLE_ARRAY>() const {
    const size_t count = in.readCount();
    return buildJsArray(rt, count, [&](size_t) {
      return facebook::jsi::Value(in.read<double>());
    });
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::BYTE_ARRAY>() const {
    const size_t size = in.readCount();
    const uint8_t* bytes = in.readBytes(size);
    return facebook::jsi::ArrayBuffer(
      rt,
      std::make_shared<jsi::ByteArrayBuffer>(bytes, size)
    );
  }

  template<>
  facebook::jsi::Value BufferDecoder::operator()<CppType::ANY>() const {
    return decodeFromBufferDynamic(rt, in);
  }

  namespace {
    /**
     * [decodeFromBuffer] for a value inside a list or a record, where the same few kinds repeat:
     * one inlined switch picks those, instead of a call and the two switches of a visit.
     */
    ALWAYS_INLINE facebook::jsi::Value decodeNested(
      const BufferDecoder& decoder,
      const ExpectedType& type
    ) {
      if (type.nullable() && !decoder.in.readPresence()) {
        return facebook::jsi::Value::null();
      }

      switch (type.kind()) {
        case CppType::INT: return decoder.operator()<CppType::INT>();
        case CppType::DOUBLE: return decoder.operator()<CppType::DOUBLE>();
        case CppType::BOOLEAN: return decoder.operator()<CppType::BOOLEAN>();
        case CppType::STRING: return decoder.operator()<CppType::STRING>();
        default: return type.visit<facebook::jsi::Value>(decoder);
      }
    }

    facebook::jsi::Value decodeRecord(const BufferDecoder& decoder, const RecordPropNames& record) {
      const RecordSchema& schema = *record.schema;
      facebook::jsi::Object result(decoder.rt);
      for (size_t i = 0; i < schema.fields.size(); i++) {
        result.setProperty(
          decoder.rt,
          record.fieldNames[i],
          decodeNested(decoder, schema.fields[i].type)
        );
      }
      return result;
    }
  } // namespace

  facebook::jsi::Value BufferDecoder::operator()(const ExpectedType::List& listType) const {
    const ExpectedType& elementType = *listType.element;
    const size_t count = in.readCount();

    if (elementType.kind() == CppType::RECORD && count > 0) {
      // The names are looked up once for the whole list. They stay where they are while it decodes,
      // also when a nested record adds its own to the cache.
      const RecordPropNames& record = PropNameIDCache::get(rt).forRecord(rt, elementType.recordSchemaId());
      const bool nullable = elementType.nullable();
      return buildJsArray(rt, count, [&](size_t) {
        if (nullable && !in.readPresence()) {
          return facebook::jsi::Value::null();
        }
        return decodeRecord(*this, record);
      });
    }

    return buildJsArray(rt, count, [&](size_t) {
      return decodeNested(*this, elementType);
    });
  }

  facebook::jsi::Value BufferDecoder::operator()(const ExpectedType::Tuple& tupleType) const {
    return buildJsArray(rt, tupleType.elements.size(), [&](const size_t i) {
      return decodeFromBuffer(rt, in, tupleType.elements[i]);
    });
  }

  facebook::jsi::Value BufferDecoder::operator()(const ExpectedType::Map& mapType) const {
    const ExpectedType& valueType = *mapType.value;
    const size_t count = in.readCount();
    PropNameIDCache& propNames = PropNameIDCache::get(rt);
    facebook::jsi::Object result(rt);
    for (size_t i = 0; i < count; i++) {
      readAdaptiveString(
        in,
        [&](const char* bytes, const size_t length) {
          facebook::jsi::Value value = decodeFromBuffer(rt, in, valueType);
          if (const facebook::jsi::PropNameID* name = propNames.forAscii(rt, {bytes, length})) {
            result.setProperty(rt, *name, std::move(value));
          } else {
            const auto uncached = facebook::jsi::PropNameID::forAscii(rt, bytes, length);
            result.setProperty(rt, uncached, std::move(value));
          }
        },
        [&](const char16_t* units, const size_t stringCount) {
          const auto name = facebook::jsi::PropNameID::forUtf16(rt, units, stringCount);
          result.setProperty(rt, name, decodeFromBuffer(rt, in, valueType));
        }
      );
    }
    return result;
  }

  facebook::jsi::Value BufferDecoder::operator()(const ExpectedType::Union& unionType) const {
    const UnionSchema& schema = *unionType.schema;
    const UnionVariantSpec& variant = unionVariantAt(schema, in.read<int32_t>());
    if (variant.kind == UnionVariantKind::LITERAL) [[unlikely]] {
      return facebook::jsi::String::createFromUtf8(rt, variant.tag);
    }

    return decodeFromBuffer(rt, in, variant.type);
  }

  facebook::jsi::Value BufferDecoder::operator()(const ExpectedType::Record& recordType) const {
    return decodeRecord(*this, PropNameIDCache::get(rt).forRecord(rt, recordType.schemaId));
  }
}
