#pragma once

#include <string_view>
#include <vector>

#include <jni.h>

#include <kolibri/JavaClass.h>

#include <expo-modules-v2/descriptor/ViewPropSpec.h>

namespace expo::modules::v2 {
  /** PROTOTYPE. `io.github.expo.modules.v2.views.ViewPropsDecoder`: describes a view's props to native code. */
  struct JViewPropsDecoder : kolibri::JavaClass<JViewPropsDecoder> {
    static constexpr std::string_view descriptor = "io/github/expo/modules/v2/views/ViewPropsDecoder";

    struct Accessors : BaseAccessors {
      /** The view's props, in the order native code indexes them. */
      std::vector<descriptor::ViewPropSpec> encodeSpec(JNIEnv* env) const;
    };

  private:
    static constexpr Method<"encodeSpec", jint()> encodeSpec{};
  };
} // namespace expo::modules::v2
