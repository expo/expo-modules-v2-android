#pragma once

#include <memory>
#include <string>

#include <react/renderer/components/view/ConcreteViewShadowNode.h>
#include <react/renderer/componentregistry/ComponentDescriptorProvider.h>
#include <react/renderer/core/ConcreteComponentDescriptor.h>

#include <expo-modules-v2/views/StagedViewProps.h>
#include <expo-modules-v2/views/ViewPropsCodec.h>

#include "ExpoViewFlavor.h"

namespace expo::modules::v2::react::views {
  using v2::views::StagedViewProps;
  using v2::views::ViewPropsCodec;

  /**
   * The key of the raw props Java gets that carries the handle of the view's staged props. Must stay
   * in sync with `ExpoViewManager.PROPS_HANDLE_KEY`.
   */
  inline constexpr const char* kPropsHandleKey = "__expoViewProps";

  class ExpoViewProps final : public facebook::react::ViewProps {
  public:
    ExpoViewProps() = default;

    /** For a commit that sets none of the base view props: they, and the staged props, stay the same. */
    ExpoViewProps(const ExpoViewProps& other) = default;

    ExpoViewProps(
      const facebook::react::PropsParserContext& context,
      const ExpoViewProps& sourceProps,
      const facebook::react::RawProps& rawProps
    )
      : facebook::react::ViewProps(context, sourceProps, rawProps), staged(sourceProps.staged) {
    }

    /**
     * The view's own props, queued for Kotlin to build by the commit that last changed them. Null
     * until a prop of the view is set: the view then has the decoder's defaults.
     */
    StagedViewProps::Shared staged;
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

    /**
     * The view's own props whose names the base view props also have, one bit for each prop index.
     * A commit that sets one of them must parse the base view props too.
     */
    uint64_t ownPropsThatAreBaseProps_ = 0;
  };
} // namespace expo::modules::v2::react::views
