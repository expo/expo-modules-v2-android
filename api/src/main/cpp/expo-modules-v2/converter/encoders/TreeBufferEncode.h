#pragma once

#include <cmath>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>

#include <kolibri/binary/BinaryBuffer.h>

#include <expo-modules-v2/descriptor/ExpectedType.h>
#include <expo-modules-v2/records/RecordRegistry.h>
#include <expo-modules-v2/unions/UnionDispatch.h>
#include <expo-modules-v2/unions/UnionSchema.h>
#include <expo-modules-v2/utils/Throw.h>

/**
 * Encodes a value that has no JavaScript runtime behind it into the bridge buffer, in the same binary
 * format as `encodeToBuffer`. The source is a tree of plain data - what `folly::dynamic` holds when
 * React Native builds its `RawProps` from it (Reanimated, `setNativeProps`, animations), on a thread
 * that has no JS runtime.
 *
 * The code is generic over an `Adapter` so that `:api`, which has no folly, can compile and test it:
 *
 *   struct Adapter {
 *     using Value = ...;
 *     static TreeKind kind(const Value&);
 *     static bool asBool(const Value&);                  // kind is BOOL
 *     static double asNumber(const Value&);              // kind is NUMBER (an integer too)
 *     static std::string_view asString(const Value&);    // kind is STRING, UTF-8
 *     static size_t size(const Value&);                  // elements of an ARRAY, entries of an OBJECT
 *     static const Value& at(const Value&, size_t);      // ARRAY element
 *     static const Value* find(const Value&, std::string_view key); // OBJECT member, or nullptr
 *     template<typename F> static void forEachEntry(const Value&, F&&); // f(string_view, const Value&)
 *   };
 *
 * What a tree cannot hold is not supported, and throws a `ConversionError` the caller logs: a
 * `ByteArray` or a binary union variant (no ArrayBuffer), a `JavaScriptValue` or `JavaScriptObject`, a
 * shared object, a function. They are exactly the types that are not `bufferSafe`, plus `ByteArray`.
 *
 * `null` and a missing key are different, as in JavaScript: a missing record field is `undefined`.
 */
namespace expo::modules::v2::tree {
  enum class TreeKind { NUL, BOOL, NUMBER, STRING, ARRAY, OBJECT };

  namespace detail {
    using kolibri::binary::BinaryBuffer;
    using kolibri::binary::Tag;

    inline std::string_view describe(const TreeKind kind) {
      switch (kind) {
        case TreeKind::NUL: return "null";
        case TreeKind::BOOL: return "a boolean";
        case TreeKind::NUMBER: return "a number";
        case TreeKind::STRING: return "a string";
        case TreeKind::ARRAY: return "an array";
        case TreeKind::OBJECT: return "an object";
      }
      return "a value";
    }

    [[noreturn]] inline void mismatch(const TreeKind got, const std::string_view expected) {
      throwConversionError({"Expected ", expected, ", got ", describe(got)});
    }

    /** Calls [put] with each UTF-16 unit of the UTF-8 [text]. Invalid UTF-8 becomes U+FFFD. */
    template<typename F>
    void forEachUtf16Unit(const std::string_view text, F&& put) {
      const auto* bytes = reinterpret_cast<const unsigned char*>(text.data());
      const size_t size = text.size();
      for (size_t i = 0; i < size;) {
        const unsigned char lead = bytes[i];
        char32_t code = 0xFFFD;
        size_t length = 1;
        size_t needed = 0;
        char32_t minimum = 0;
        if (lead < 0x80) {
          code = lead;
        } else if ((lead & 0xE0) == 0xC0) {
          code = lead & 0x1F;
          needed = 1;
          minimum = 0x80;
        } else if ((lead & 0xF0) == 0xE0) {
          code = lead & 0x0F;
          needed = 2;
          minimum = 0x800;
        } else if ((lead & 0xF8) == 0xF0) {
          code = lead & 0x07;
          needed = 3;
          minimum = 0x10000;
        }
        if (needed != 0) {
          // The continuation bytes i+1 .. i+needed must exist and look like 10xxxxxx.
          bool valid = i + needed < size;
          for (size_t k = 1; valid && k <= needed; k++) {
            if ((bytes[i + k] & 0xC0) != 0x80) {
              valid = false;
            } else {
              code = (code << 6) | (bytes[i + k] & 0x3F);
            }
          }
          if (valid && code >= minimum && code <= 0x10FFFF && !(code >= 0xD800 && code <= 0xDFFF)) {
            length = needed + 1;
          } else {
            code = 0xFFFD;
          }
        }
        i += length;
        if (code >= 0x10000) {
          code -= 0x10000;
          put(static_cast<char16_t>(0xD800 + (code >> 10)));
          put(static_cast<char16_t>(0xDC00 + (code & 0x3FF)));
        } else {
          put(static_cast<char16_t>(code));
        }
      }
    }

    /**
     * Writes [text] in the format of `writeJsiString`: an `i32` prefix, the count of ASCII bytes, or
     * the negated count of UTF-16 units, then the payload. Invalid UTF-8 becomes U+FFFD.
     */
    inline void writeUtf8String(const std::string_view text, BinaryBuffer& out) {
      bool ascii = true;
      for (const char c: text) {
        if (static_cast<unsigned char>(c) >= 0x80) {
          ascii = false;
          break;
        }
      }
      if (ascii) {
        out.write<int32_t>(static_cast<int32_t>(text.size()));
        out.writeBytes(text.data(), text.size());
        return;
      }

      const size_t prefixOffset = out.size();
      out.write<int32_t>(0);
      int32_t units = 0;
      forEachUtf16Unit(text, [&](const char16_t unit) {
        out.write<char16_t>(unit);
        units++;
      });
      out.writeAt<int32_t>(prefixOffset, -units);
    }

    template<typename A>
    using Value = typename A::Value;

    template<typename A>
    void encode(const Value<A>& value, const ExpectedType& type, BinaryBuffer& out);

    template<typename A>
    double numberOf(const Value<A>& value) {
      if (A::kind(value) != TreeKind::NUMBER) [[unlikely]] {
        mismatch(A::kind(value), "a number");
      }
      return A::asNumber(value);
    }

    template<typename A>
    bool boolOf(const Value<A>& value) {
      if (A::kind(value) != TreeKind::BOOL) [[unlikely]] {
        mismatch(A::kind(value), "a boolean");
      }
      return A::asBool(value);
    }

    template<typename A>
    void requireArray(const Value<A>& value) {
      if (A::kind(value) != TreeKind::ARRAY) [[unlikely]] {
        mismatch(A::kind(value), "an array");
      }
    }

    template<typename A, typename T>
    void encodeScalarArray(const Value<A>& value, BinaryBuffer& out, T (*convert)(const Value<A>&)) {
      requireArray<A>(value);
      const size_t size = A::size(value);
      out.write<int32_t>(static_cast<int32_t>(size));
      for (size_t i = 0; i < size; i++) {
        out.write<T>(convert(A::at(value, i)));
      }
    }

    /** `encodeToBufferDynamic`: a value without a declared type, each element tagged. */
    template<typename A>
    void encodeAny(const Value<A>& value, BinaryBuffer& out) {
      switch (A::kind(value)) {
        case TreeKind::NUL:
          return out.writeTag(Tag::NULLTAG);
        case TreeKind::BOOL:
          out.writeTag(Tag::BOOLEAN);
          return out.write<uint8_t>(A::asBool(value) ? 1 : 0);
        case TreeKind::NUMBER:
          out.writeTag(Tag::DOUBLE);
          return out.write<double>(A::asNumber(value));
        case TreeKind::STRING:
          out.writeTag(Tag::STRING);
          return writeUtf8String(A::asString(value), out);
        case TreeKind::ARRAY: {
          const size_t size = A::size(value);
          out.writeTag(Tag::LIST);
          out.write<int32_t>(static_cast<int32_t>(size));
          bool allNumbers = size > 0;
          for (size_t i = 0; allNumbers && i < size; i++) {
            allNumbers = A::kind(A::at(value, i)) == TreeKind::NUMBER;
          }
          if (allNumbers) {
            out.writeTag(Tag::DOUBLE);
            for (size_t i = 0; i < size; i++) {
              out.write<double>(A::asNumber(A::at(value, i)));
            }
            return;
          }
          out.writeTag(Tag::TAGGED);
          for (size_t i = 0; i < size; i++) {
            encodeAny<A>(A::at(value, i), out);
          }
          return;
        }
        case TreeKind::OBJECT: {
          out.writeTag(Tag::MAP);
          out.write<int32_t>(static_cast<int32_t>(A::size(value)));
          A::forEachEntry(value, [&](const std::string_view key, const Value<A>& entry) {
            writeUtf8String(key, out);
            encodeAny<A>(entry, out);
          });
          return;
        }
      }
    }

    // --- Unions: `convertUnion` for a tree -------------------------------------------------------

    template<typename A>
    bool kindMightTake(const ExpectedType& type, const Value<A>& value) {
      const TreeKind kind = A::kind(value);
      switch (type.kind()) {
        case CppType::BOOLEAN:
          return kind == TreeKind::BOOL;
        case CppType::INT:
        case CppType::LONG:
        case CppType::FLOAT:
        case CppType::DOUBLE:
          return kind == TreeKind::NUMBER;
        case CppType::STRING:
          return kind == TreeKind::STRING;
        case CppType::ANY:
        case CppType::JS_VALUE:
        case CppType::UNIT:
        case CppType::UNION:
          return true;
        default:
          return kind == TreeKind::ARRAY || kind == TreeKind::OBJECT;
      }
    }

    template<typename A>
    bool elementMightTake(const ExpectedType& type, const Value<A>& value) {
      if (A::kind(value) == TreeKind::NUL) {
        return type.nullable() || type.kind() == CppType::JS_VALUE || type.kind() == CppType::ANY;
      }
      return kindMightTake<A>(type, value);
    }

    template<typename A>
    bool recordMightTake(const ExpectedType& recordType, const Value<A>& object) {
      const RecordSchema& schema = RecordRegistry::get(recordType.recordSchemaId());
      for (const RecordFieldSpec& field: schema.fields) {
        const Value<A>* fieldValue = A::find(object, field.name);
        if (fieldValue == nullptr || A::kind(*fieldValue) == TreeKind::NUL) {
          const bool absentOptional = field.optional && fieldValue == nullptr;
          if (!absentOptional && !field.type.nullable() && field.type.kind() != CppType::JS_VALUE) {
            return false;
          }
          continue;
        }
        if (!kindMightTake<A>(field.type, *fieldValue)) {
          return false;
        }
      }
      return true;
    }

    template<typename A>
    bool unionVariantMightConvert(const UnionVariantSpec& variant, const Value<A>& value) {
      switch (variant.kind) {
        case UnionVariantKind::ARRAY: {
          const size_t size = A::size(value);
          if (size == 0) {
            return true;
          }
          const Value<A>& first = A::at(value, 0);
          switch (variant.type.kind()) {
            case CppType::LIST:
              return elementMightTake<A>(variant.type.listElement(), first);
            case CppType::INT_ARRAY:
            case CppType::LONG_ARRAY:
            case CppType::FLOAT_ARRAY:
            case CppType::DOUBLE_ARRAY:
              return A::kind(first) == TreeKind::NUMBER;
            case CppType::BOOLEAN_ARRAY:
              return A::kind(first) == TreeKind::BOOL;
            default:
              return true;
          }
        }
        case UnionVariantKind::OBJECT: {
          if (variant.type.kind() == CppType::RECORD) {
            return recordMightTake<A>(variant.type, value);
          }
          if (A::size(value) == 0) {
            return true;
          }
          bool might = true;
          bool first = true;
          A::forEachEntry(value, [&](const std::string_view, const Value<A>& entry) {
            if (first) {
              might = elementMightTake<A>(variant.type.mapValue(), entry);
              first = false;
            }
          });
          return might;
        }
        default:
          return true;
      }
    }

    /** Whether a variant of [kind] can take [value] at all; a tree holds no binary or shared object. */
    template<typename A>
    bool unionVariantMightTake(const UnionVariantKind kind, const Value<A>& value) {
      const TreeKind got = A::kind(value);
      switch (kind) {
        case UnionVariantKind::BOOLEAN:
          return got == TreeKind::BOOL;
        case UnionVariantKind::NUMBER:
          return got == TreeKind::NUMBER;
        case UnionVariantKind::STRING:
        case UnionVariantKind::LITERAL:
          return got == TreeKind::STRING;
        case UnionVariantKind::ARRAY:
          return got == TreeKind::ARRAY;
        case UnionVariantKind::OBJECT:
          return got == TreeKind::OBJECT;
        case UnionVariantKind::BINARY:
        case UnionVariantKind::SHARED_OBJECT:
        case UnionVariantKind::ANY_OBJECT:
          return false;
        case UnionVariantKind::ANY:
          return true;
      }
      return true;
    }

    [[noreturn]] inline void noUnionVariant(const UnionSchema& schema, const TreeKind got) {
      throwConversionError({
        "Expected ",
        schema.name,
        " (one of its ",
        std::to_string(schema.variants.size()),
        " variants), got ",
        describe(got),
      });
    }

    template<typename A>
    void encodeUnion(const Value<A>& value, const UnionSchema& schema, BinaryBuffer& out) {
      auto attempt = [&](const size_t index, const UnionVariantSpec& variant) {
        // A variant that refuses the value may have written part of it: the next one starts over.
        const size_t start = out.size();
        try {
          out.write<int32_t>(static_cast<int32_t>(index));
          if (variant.kind != UnionVariantKind::LITERAL) [[likely]] {
            encode<A>(value, variant.type, out);
          }
        } catch (const ConversionError&) {
          out.setSize(start);
          throw;
        }
      };

      std::optional<size_t> last;
      std::optional<ConversionError> lastError;
      std::optional<std::string> string;
      for (size_t index = 0; index < schema.variants.size(); index++) {
        const UnionVariantSpec& variant = schema.variants[index];
        if (!unionVariantMightTake<A>(variant.kind, value)) {
          continue;
        }
        const bool ruledOut =
          (variant.kind == UnionVariantKind::NUMBER && !unionNumberFits(variant.type, A::asNumber(value))) ||
          (variant.checkBeforeTrying && !unionVariantMightConvert<A>(variant, value));
        if (ruledOut) {
          last = index;
          lastError.reset();
          continue;
        }
        if (variant.kind == UnionVariantKind::LITERAL) {
          if (!string) {
            string = std::string(A::asString(value));
          }
          if (*string != variant.tag) {
            continue;
          }
        }
        try {
          return attempt(index, variant);
        } catch (const ConversionError& error) {
          last = index;
          lastError = error;
        }
      }

      if (lastError) {
        throw *lastError;
      }
      if (last) {
        return attempt(*last, schema.variants[*last]);
      }
      noUnionVariant(schema, A::kind(value));
    }

    // --- The type visitor ------------------------------------------------------------------------

    template<typename A>
    struct Encoder {
      const Value<A>& value;
      BinaryBuffer& out;

      template<CppType K>
      void operator()() const {
        if constexpr (K == CppType::INT) {
          out.write<int32_t>(static_cast<int32_t>(numberOf<A>(value)));
        } else if constexpr (K == CppType::LONG) {
          out.write<int64_t>(static_cast<int64_t>(numberOf<A>(value)));
        } else if constexpr (K == CppType::FLOAT) {
          out.write<float>(static_cast<float>(numberOf<A>(value)));
        } else if constexpr (K == CppType::DOUBLE) {
          out.write<double>(numberOf<A>(value));
        } else if constexpr (K == CppType::BOOLEAN) {
          out.write<uint8_t>(boolOf<A>(value) ? 1 : 0);
        } else if constexpr (K == CppType::BOOLEAN_ARRAY) {
          encodeScalarArray<A, uint8_t>(value, out, [](const Value<A>& v) -> uint8_t { return boolOf<A>(v) ? 1 : 0; });
        } else if constexpr (K == CppType::INT_ARRAY) {
          encodeScalarArray<A, int32_t>(value, out, [](const Value<A>& v) {
            return static_cast<int32_t>(numberOf<A>(v));
          });
        } else if constexpr (K == CppType::LONG_ARRAY) {
          encodeScalarArray<A, int64_t>(value, out, [](const Value<A>& v) {
            return static_cast<int64_t>(numberOf<A>(v));
          });
        } else if constexpr (K == CppType::FLOAT_ARRAY) {
          encodeScalarArray<A, float>(value, out, [](const Value<A>& v) {
            return static_cast<float>(numberOf<A>(v));
          });
        } else if constexpr (K == CppType::DOUBLE_ARRAY) {
          encodeScalarArray<A, double>(value, out, [](const Value<A>& v) { return numberOf<A>(v); });
        } else if constexpr (K == CppType::UNIT) {
          // Nothing crosses.
        } else if constexpr (K == CppType::STRING) {
          if (A::kind(value) != TreeKind::STRING) [[unlikely]] {
            mismatch(A::kind(value), "a string");
          }
          writeUtf8String(A::asString(value), out);
        } else if constexpr (K == CppType::ANY) {
          encodeAny<A>(value, out);
        } else {
          // BYTE_ARRAY, JS_VALUE and JS_OBJECT.
          throwConversionError({"This type cannot be set from props without a JavaScript runtime"});
        }
      }

      void operator()(const ExpectedType::List& listType) const {
        requireArray<A>(value);
        const size_t size = A::size(value);
        out.write<int32_t>(static_cast<int32_t>(size));
        for (size_t i = 0; i < size; i++) {
          encode<A>(A::at(value, i), *listType.element, out);
        }
      }

      void operator()(const ExpectedType::Tuple& tupleType) const {
        requireArray<A>(value);
        const size_t size = A::size(value);
        if (size != tupleType.elements.size()) [[unlikely]] {
          throwConversionError({
            "Expected an array of ",
            std::to_string(tupleType.elements.size()),
            " elements, got ",
            std::to_string(size),
          });
        }
        for (size_t i = 0; i < size; i++) {
          encode<A>(A::at(value, i), tupleType.elements[i], out);
        }
      }

      void operator()(const ExpectedType::Map& mapType) const {
        if (A::kind(value) != TreeKind::OBJECT) [[unlikely]] {
          mismatch(A::kind(value), "an object");
        }
        out.write<int32_t>(static_cast<int32_t>(A::size(value)));
        A::forEachEntry(value, [&](const std::string_view key, const Value<A>& entry) {
          writeUtf8String(key, out);
          encode<A>(entry, *mapType.value, out);
        });
      }

      void operator()(const ExpectedType::Record& recordType) const {
        if (A::kind(value) != TreeKind::OBJECT) [[unlikely]] {
          mismatch(A::kind(value), "an object");
        }
        const RecordSchema& schema = RecordRegistry::get(recordType.schemaId);
        for (const RecordFieldSpec& field: schema.fields) {
          const Value<A>* fieldValue = A::find(value, field.name);
          const bool isNull = fieldValue == nullptr || A::kind(*fieldValue) == TreeKind::NUL;
          if (isNull && !field.type.nullable() && field.type.kind() != CppType::JS_VALUE &&
              !(field.optional && fieldValue == nullptr)) {
            throwConversionError({
              "Record '",
              schema.name,
              "': field '",
              field.name,
              "' is null or missing but declared non-nullable",
            });
          }
          if (field.optional) {
            const bool present = fieldValue != nullptr;
            out.write<uint8_t>(present ? 1 : 0);
            if (!present) {
              continue;
            }
          }
          if (fieldValue == nullptr) {
            // A nullable field that is missing: the same as null.
            out.write<uint8_t>(0);
            continue;
          }
          encode<A>(*fieldValue, field.type, out);
        }
      }

      void operator()(const ExpectedType::Union& unionType) const {
        encodeUnion<A>(value, *unionType.schema, out);
      }

      void operator()(const ExpectedType::SharedObject&) const {
        throwConversionError({"A shared object cannot be set from props without a JavaScript runtime"});
      }

      void operator()(const ExpectedType::Function&) const {
        throwConversionError({"A function cannot be set from props without a JavaScript runtime"});
      }
    };

    template<typename A>
    void encode(const Value<A>& value, const ExpectedType& type, BinaryBuffer& out) {
      const bool isNull = A::kind(value) == TreeKind::NUL;
      if (isNull && !type.nullable()) [[unlikely]] {
        throwConversionError({
          "Cannot convert null/undefined into a non-nullable ",
          type.kotlinType(),
          " slot",
        });
      }
      if (type.nullable()) {
        out.write<uint8_t>(isNull ? 0 : 1);
      }
      if (isNull) {
        return;
      }
      type.visit<void>(Encoder<A>{value, out});
    }
  } // namespace detail

  /**
   * Writes [value] as a value of [type], as `encodeToBuffer` writes the same value from JavaScript.
   * Throws a `ConversionError` when it doesn't fit, or when [type] needs a JavaScript runtime.
   */
  template<typename A>
  void encodeTreeToBuffer(
    const typename A::Value& value,
    const ExpectedType& type,
    kolibri::binary::BinaryBuffer& out
  ) {
    detail::encode<A>(value, type, out);
  }
} // namespace expo::modules::v2::tree
