#include "ExpoViewComponentDescriptor.h"

#include <exception>
#include <stdexcept>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include <jsi/JSIDynamic.h>
#include <react/featureflags/ReactNativeFeatureFlags.h>
#include <react/renderer/core/DynamicPropsUtilities.h>

#include <expo-modules-v2/utils/Log.h>

#include "RawPropsAccess.h"

namespace jsi = facebook::jsi;
namespace rn = facebook::react;

namespace expo::modules::v2::react::views {
  const char ExpoViewComponentName[] = "ExpoModulesV2View";

  ExpoViewComponentDescriptor::ExpoViewComponentDescriptor(const rn::ComponentDescriptorParameters& parameters)
    : ConcreteComponentDescriptor(parameters) {
    // `react_native_assert` is compiled out of release builds, where a missing flavor would crash
    // later on a null pointer.
    if (flavor_ == nullptr || flavor().codec == nullptr) {
      throw std::invalid_argument("ExpoViewComponentDescriptor requires an ExpoViewFlavor with a codec");
    }
  }

  rn::ComponentDescriptorProvider ExpoViewComponentDescriptor::provider(std::shared_ptr<const ExpoViewFlavor> flavor) {
    const char* name = flavor->name.c_str();
    return rn::ComponentDescriptorProvider{
      .handle = reinterpret_cast<rn::ComponentHandle>(name),
      .name = name,
      .flavor = std::move(flavor),
      .constructor = &rn::concreteComponentDescriptorConstructor<ExpoViewComponentDescriptor>,
    };
  }

  rn::ComponentHandle ExpoViewComponentDescriptor::getComponentHandle() const {
    return reinterpret_cast<rn::ComponentHandle>(getComponentName());
  }

  rn::ComponentName ExpoViewComponentDescriptor::getComponentName() const {
    return flavor().name.c_str();
  }

  rn::Props::Shared ExpoViewComponentDescriptor::cloneProps(
    const rn::PropsParserContext& context,
    const rn::Props::Shared& props,
    rn::RawProps rawProps
  ) const {
    if (!props && rawProps.isEmpty()) {
      return ExpoViewShadowNode::defaultSharedProps();
    }
    const auto& sourceProps = props
      ? static_cast<const ExpoViewProps&>(*props)
      : *ExpoViewShadowNode::defaultSharedProps();
    const ViewPropsCodec& codec = *flavor().codec;

    // The iterator-setter path, as React Native's own descriptor takes it behind
    // `enableCppPropsIteratorSetter` (off on Android by default): copies the source props and sets
    // each raw prop by name, where the classic path parses every base view prop. The view's own props
    // are names `setProp` doesn't know, so it skips them.
    auto newProps = std::make_shared<ExpoViewProps>(sourceProps);
    bool passDone = false;

    if (const auto jsiProps = jsiRawProps(rawProps)) {
      jsi::Runtime& rt = jsiProps->runtime;
      try {
        // One walk over the props of the update does all three jobs: it sets the base view props,
        // picks out the view's props to encode, and builds the raw props Java gets. React Native's own
        // path walks the props object once for each.
        const jsi::Object object = jsiProps->value.asObject(rt);
        const jsi::Array names = object.getPropertyNames(rt);
        const size_t count = names.size(rt);
        std::vector<std::pair<size_t, jsi::Value>> encodedValues;
#ifdef RN_SERIALIZABLE_STATE
        folly::dynamic dynamicProps = folly::dynamic::object();
#endif
        for (size_t i = 0; i < count; i++) {
          const jsi::String name = names.getValueAtIndex(rt, i).getString(rt);
          jsi::Value value = object.getProperty(rt, name);
          std::string key = name.utf8(rt);
          if (const auto index = codec.indexOf(key); index && !codec.isInline(*index)) {
            encodedValues.emplace_back(*index, std::move(value));
            continue;
          }
          newProps->setProp(
            context,
            RAW_PROPS_KEY_HASH(std::string_view{key}),
            key.c_str(),
            rn::RawValue{rt, value}
          );
#ifdef RN_SERIALIZABLE_STATE
          // As `RawProps::toDynamic` does: an undefined value is no prop.
          if (!value.isUndefined()) {
            dynamicProps[std::move(key)] = jsi::dynamicFromValue(rt, value);
          }
#endif
        }
        // Null when none of the view's props was set or encoded: the copy keeps the encoded props of
        // `sourceProps`.
        if (auto encoded = codec.encode(rt, encodedValues, sourceProps.encoded)) {
          newProps->encoded = std::move(encoded);
        }
#ifdef RN_SERIALIZABLE_STATE
        // What `initializeDynamicProps` would make of the same walk.
        newProps->rawProps = rn::ReactNativeFeatureFlags::enableAccumulatedUpdatesInRawPropsAndroid()
          ? rn::mergeDynamicProps(sourceProps.rawProps, dynamicProps, rn::NullValueStrategy::Override)
          : std::move(dynamicProps);
#endif
        passDone = true;
      } catch (const std::exception& error) {
        logLine(std::string("Props of '") + flavor().name + "' were not encoded: " + error.what());
      }
    }
    if (!passDone) {
      // Props that come as `folly::dynamic`, with no runtime (Reanimated, `setNativeProps`, animations),
      // set the base view props only. PROTOTYPE: they aren't encoded yet and keep the encoded props of
      // `sourceProps`. iOS converts them back to JSI values in a runtime it can use on the current
      // thread.
      rawProps.forEachItem([&](std::string_view name, const rn::RawValue& value) {
        newProps->setProp(context, RAW_PROPS_KEY_HASH(name), name.data(), value);
      });
#ifdef RN_SERIALIZABLE_STATE
      newProps->initializeDynamicProps(sourceProps, rawProps, [&codec](const std::string& key) {
        return codec.isEncoded(key);
      });
#endif
    }

#ifdef RN_SERIALIZABLE_STATE
    // What Java gets as the view's `ReactStylesDiffMap`: the base view props, the view's inline props
    // (strings, numbers and booleans) as they are, and in place of its other props the handle of their
    // encoded form. Those are never turned into `folly::dynamic` and then into a `ReadableNativeMap`.
    // Only when they changed: a commit that leaves them alone shares them with `sourceProps`, so the
    // handle the view mounted last keeps resolving.
    // As a double: `ReadableNativeMap` turns every number into one, `INT64` included. Handles count
    // up from 1, so they stay exact up to 2^53.
    if (newProps->encoded && newProps->encoded != sourceProps.encoded) {
      newProps->rawProps[kEncodedPropsKey] = static_cast<double>(newProps->encoded->handle());
    }
#endif
    return newProps;
  }

  const ExpoViewFlavor& ExpoViewComponentDescriptor::flavor() const {
    return *std::static_pointer_cast<const ExpoViewFlavor>(flavor_);
  }
} // namespace expo::modules::v2::react::views
