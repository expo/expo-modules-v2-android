#pragma once

#include <string>
#include <string_view>

#include <expo-modules-v2/converter/encoders/TreeBufferEncode.h>
#include <expo-modules-v2/converter/encoders/TreeJniEncode.h>
#include <expo-modules-v2/utils/Throw.h>
#include <expo-modules-v2/views/PropsSource.h>

namespace expo::modules::v2::views {
  /**
   * A props object that is a tree of plain data, such as a `folly::dynamic` object, read through an
   * `Adapter` (see `TreeBufferEncode.h`). Holds a reference: [props] must outlive the source.
   *
   * Buffered props are written to the bridge buffer; the props that cross as JNI objects (primitive
   * arrays, `Any`) are made by `encodeTreeToJni`. What a tree cannot make fails that prop alone.
   */
  template<typename A>
  class TreePropsSource final : public PropsSource {
  public:
    explicit TreePropsSource(const typename A::Value& props) : props_(props) {
    }

    void forEachKey(const std::function<void(std::string_view)>& visit) const override {
      if (A::kind(props_) != tree::TreeKind::OBJECT) {
        return;
      }
      A::forEachEntry(props_, [&](const std::string_view key, const typename A::Value&) { visit(key); });
    }

    bool load(const std::string_view name) override {
      current_ = A::find(props_, name);
      return current_ != nullptr && A::kind(*current_) != tree::TreeKind::NUL;
    }

    bool boolean() override { return tree::detail::boolOf<A>(*current_); }

    double number() override { return tree::detail::numberOf<A>(*current_); }

    void encodeBuffered(const ExpectedType& type, kolibri::binary::BinaryBuffer& out) override {
      try {
        tree::encodeTreeToBuffer<A>(*current_, type, out);
      } catch (const kolibri::binary::BufferOverflow&) {
        // The slow mode needs JNI objects, which a tree can't make: the prop that doesn't fit fails
        // alone, so the codec keeps the fast mode for the others.
        throwConversionError({"The value of a ", type.kotlinType(), " prop does not fit the bridge buffer"});
      }
    }

    jobject encodeObject(JNIEnv* env, const ExpectedType& type) override {
      return tree::encodeTreeToJni<A>(env, *current_, type);
    }

  private:
    const typename A::Value& props_;
    const typename A::Value* current_ = nullptr;
  };
} // namespace expo::modules::v2::views
