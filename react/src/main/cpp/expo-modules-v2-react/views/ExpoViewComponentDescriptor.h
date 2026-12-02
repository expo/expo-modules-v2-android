#pragma once

#include <memory>
#include <string>

#include <react/renderer/components/view/ConcreteViewShadowNode.h>
#include <react/renderer/componentregistry/ComponentDescriptorProvider.h>
#include <react/renderer/core/ConcreteComponentDescriptor.h>

#include <expo-modules-v2/views/EncodedViewProps.h>
#include <expo-modules-v2/views/ViewPropsCodec.h>

#include "ExpoViewFlavor.h"

namespace expo::modules::v2::react::views {
  using v2::views::EncodedViewProps;
  using v2::views::ViewPropsCodec;

  /**
   * The key of the raw props Java gets that carries the handle of the view's encoded props. Must stay
   * in sync with `ExpoViewManager.ENCODED_PROPS_KEY`.
   */
  inline constexpr const char* kEncodedPropsKey = "__expoViewProps";

  class ExpoViewProps final : public facebook::react::ViewProps {
  public:
    ExpoViewProps() = default;

    ExpoViewProps(
      const facebook::react::PropsParserContext& context,
      const ExpoViewProps& sourceProps,
      const facebook::react::RawProps& rawProps
    )
      : facebook::react::ViewProps(context, sourceProps, rawProps), encoded(sourceProps.encoded) {
    }

    /** Null until a prop of the view is set: the view then has the decoder's defaults. */
    EncodedViewProps::Shared encoded;
  };

  extern const char ExpoViewComponentName[];

  using ExpoViewShadowNode = facebook::react::ConcreteViewShadowNode<ExpoViewComponentName, ExpoViewProps>;

  class ExpoViewComponentDescriptor final
    : public facebook::react::ConcreteComponentDescriptor<ExpoViewShadowNode> {
  public:
    explicit ExpoViewComponentDescriptor(const facebook::react::ComponentDescriptorParameters& parameters);

    static facebook::react::ComponentDescriptorProvider provider(std::shared_ptr<const ExpoViewFlavor> flavor);

    facebook::react::ComponentHandle getComponentHandle() const override;

    facebook::react::ComponentName getComponentName() const override;

    facebook::react::Props::Shared cloneProps(
      const facebook::react::PropsParserContext& context,
      const facebook::react::Props::Shared& props,
      facebook::react::RawProps rawProps
    ) const override;

  private:
    const ExpoViewFlavor& flavor() const;
  };
} // namespace expo::modules::v2::react::views
