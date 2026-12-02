#pragma once

#include <string>

#include <expo-modules-v2/descriptor/ExpectedType.h>

namespace expo::modules::v2::descriptor {
  /** PROTOTYPE. One prop of a view, as Kotlin's `ViewPropsDecoder.encodeSpec` describes it. */
  struct ViewPropSpec {
    /** The name JavaScript sets the prop by. */
    std::string name;

    /** The type the prop's value is encoded as. */
    ExpectedType type;

    /**
     * Whether the prop stays in the raw props as it is (a string, a number or a boolean), for the
     * view manager to read there. Such a prop is never encoded.
     */
    bool isInline = false;
  };
} // namespace expo::modules::v2::descriptor
