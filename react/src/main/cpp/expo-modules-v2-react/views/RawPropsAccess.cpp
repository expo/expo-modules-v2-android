#include "RawPropsAccess.h"

#include "PrivateField.h"

namespace {
  using facebook::react::RawProps;
  using facebook::react::RawPropsParser;

  using expo::modules::v2::react::views::detail::FieldTag;
  using expo::modules::v2::react::views::detail::field;

  struct RawPropsMode : FieldTag<RawPropsMode, RawProps::Mode RawProps::*> {};
  struct RawPropsRuntime : FieldTag<RawPropsRuntime, facebook::jsi::Runtime* RawProps::*> {};
  struct RawPropsValue : FieldTag<RawPropsValue, facebook::jsi::Value RawProps::*> {};
  struct RawPropsDynamic : FieldTag<RawPropsDynamic, folly::dynamic RawProps::*> {};
  struct RawPropsParserKeys : FieldTag<RawPropsParserKeys, std::vector<std::string_view> RawPropsParser::*> {};
} // namespace

// Explicit instantiations may name private and protected members; they must be in the template's namespace.
namespace expo::modules::v2::react::views::detail {
  template struct PrivateField<RawPropsMode, &RawProps::mode_>;
  template struct PrivateField<RawPropsRuntime, &RawProps::runtime_>;
  template struct PrivateField<RawPropsValue, &RawProps::value_>;
  template struct PrivateField<RawPropsDynamic, &RawProps::dynamic_>;
  template struct PrivateField<RawPropsParserKeys, &RawPropsParser::keys_>;
} // namespace expo::modules::v2::react::views::detail

namespace expo::modules::v2::react::views {
  const std::vector<std::string_view>& rawPropsParserKeys(const RawPropsParser& parser) {
    return field<RawPropsParserKeys>(parser);
  }

  std::optional<JSIRawProps> jsiRawProps(const RawProps& rawProps) {
    if (field<RawPropsMode>(rawProps) != RawProps::Mode::JSI) {
      return std::nullopt;
    }

    return JSIRawProps{
      .runtime = *field<RawPropsRuntime>(rawProps),
      .value = field<RawPropsValue>(rawProps),
    };
  }

  const folly::dynamic* dynamicRawProps(const RawProps& rawProps) {
    if (field<RawPropsMode>(rawProps) != RawProps::Mode::Dynamic) {
      return nullptr;
    }

    return &field<RawPropsDynamic>(rawProps);
  }
} // namespace expo::modules::v2::react::views
