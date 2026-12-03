#include "RawPropsAccess.h"

namespace {
  using facebook::react::RawProps;
  using facebook::react::RawPropsParser;

  /**
   * Declares the accessor of a private member of type [Member]. The tag is the accessor's argument, so
   * argument-dependent lookup finds it.
   */
  template<typename Member>
  struct Access {
    friend Member memberPointer(Access);
  };

  /**
   * Defines the accessor of [member] to return it.
   */
  template<auto member>
  struct PrivateMember {
    friend decltype(member) memberPointer(Access<decltype(member)>) { return member; }
  };

  template struct PrivateMember<&RawProps::mode_>;
  template struct PrivateMember<&RawProps::runtime_>;
  template struct PrivateMember<&RawProps::value_>;
  template struct PrivateMember<&RawPropsParser::keys_>;

  /** The private field of type [T] of [object], an instance of [Owner]. */
  template<typename T, typename Owner>
  const T& field(const Owner& object) {
    return object.*memberPointer(Access<T Owner::*>{});
  }
} // namespace

namespace expo::modules::v2::react::views {
  const std::vector<std::string_view>& rawPropsParserKeys(const RawPropsParser& parser) {
    return field<std::vector<std::string_view>>(parser);
  }

  std::optional<JSIRawProps> jsiRawProps(const RawProps& rawProps) {
    if (field<RawProps::Mode>(rawProps) != RawProps::Mode::JSI) {
      return std::nullopt;
    }

    return JSIRawProps{
      .runtime = *field<facebook::jsi::Runtime*>(rawProps),
      .value = field<facebook::jsi::Value>(rawProps),
    };
  }
} // namespace expo::modules::v2::react::views
