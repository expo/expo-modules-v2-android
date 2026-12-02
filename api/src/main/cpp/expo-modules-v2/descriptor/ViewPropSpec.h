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
  };
} // namespace expo::modules::v2::descriptor
