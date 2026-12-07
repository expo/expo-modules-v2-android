#pragma once

#include <string>
#include <string_view>

#include <expo-modules-v2/converter/encoders/TreeBufferEncode.h>
#include <expo-modules-v2/utils/Throw.h>
#include <expo-modules-v2/views/PropsSource.h>

namespace expo::modules::v2::views {
  /**
   * A props object that is a tree of plain data, such as a `folly::dynamic` object, read through an
   * `Adapter` (see `TreeBufferEncode.h`). Holds a reference: [props] must outlive the source.
   *
   * It writes to the bridge buffer only. The slow mode, where every value is a JNI object, and the
   * object wire are not supported: such a prop fails, and the codec logs it.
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

    jobject encodeObject(JNIEnv*, const ExpectedType& type) override {
      throwConversionError({
        "A ",
        type.kotlinType(),
        " prop cannot be set from props without a JavaScript runtime, unless it rides the bridge buffer",
      });
    }

  private:
    const typename A::Value& props_;
    const typename A::Value* current_ = nullptr;
  };
} // namespace expo::modules::v2::views
