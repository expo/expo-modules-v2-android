#include "ExpoViewComponentDescriptor.h"

#include <exception>
#include <stdexcept>
#include <utility>

#include <react/featureflags/ReactNativeFeatureFlags.h>

#include <expo-modules-v2/utils/Log.h>

#include "RawPropsAccess.h"

namespace expo::modules::v2::react::views {
  const char ExpoViewComponentName[] = "ExpoModulesV2View";

#ifdef RN_SERIALIZABLE_STATE
  namespace {
    /** Whether [rawProps] holds the props handle and nothing else, as after a commit that set no base view prop. */
    bool holdsOnlyTheHandle(const folly::dynamic& rawProps) {
      if (!rawProps.isObject() || rawProps.size() != 1) {
        return false;
      }
      const folly::dynamic& key = rawProps.items().begin()->first;
      return key.isString() && key.getString() == kPropsHandleKey;
    }

    /** Sets the props handle in [rawProps]. When it is all they hold, sets it in place, with no hash. */
    void writeHandle(folly::dynamic& rawProps, const double handle) {
      if (holdsOnlyTheHandle(rawProps)) {
        rawProps.items().begin()->second = handle;
        return;
      }
      rawProps[kPropsHandleKey] = handle;
    }
  } // namespace
#endif

  ExpoViewComponentDescriptor::ExpoViewComponentDescriptor(const facebook::react::ComponentDescriptorParameters& parameters)
    : ConcreteComponentDescriptor(parameters) {
    // `react_native_assert` is compiled out of release builds, where a missing flavor would crash
    // later on a null pointer.
    if (flavor_ == nullptr || flavor().codec == nullptr) {
      throw std::invalid_argument("ExpoViewComponentDescriptor requires an ExpoViewFlavor with a codec");
    }
    // The parser reads the base view props by name, so it also takes an own prop of the same name,
    // like `accessible` or `width`, into the C++ props that RN lays out and mounts with.
    for (const std::string_view key : rawPropsParserKeys(rawPropsParser_)) {
      if (const auto index = flavor().codec->indexOf(key)) {
        ownPropsThatAreBaseProps_ |= uint64_t{1} << *index;
      }
    }
  }

  facebook::react::ComponentDescriptorProvider ExpoViewComponentDescriptor::provider(std::shared_ptr<const ExpoViewFlavor> flavor) {
    const char* name = flavor->name.c_str();
    return facebook::react::ComponentDescriptorProvider{
      .handle = reinterpret_cast<facebook::react::ComponentHandle>(name),
      .name = name,
      .flavor = std::move(flavor),
      .constructor = &facebook::react::concreteComponentDescriptorConstructor<ExpoViewComponentDescriptor>,
    };
  }

  facebook::react::ComponentHandle ExpoViewComponentDescriptor::getComponentHandle() const {
    return reinterpret_cast<facebook::react::ComponentHandle>(getComponentName());
  }

  facebook::react::ComponentName ExpoViewComponentDescriptor::getComponentName() const {
    return flavor().name.c_str();
  }

  facebook::react::Props::Shared ExpoViewComponentDescriptor::cloneProps(
    const facebook::react::PropsParserContext& context,
    const facebook::react::Props::Shared& props,
    facebook::react::RawProps rawProps
  ) const {
    if (!props && rawProps.isEmpty()) {
      return ExpoViewShadowNode::defaultSharedProps();
    }
    const auto& sourceProps = props
      ? static_cast<const ExpoViewProps&>(*props)
      : *ExpoViewShadowNode::defaultSharedProps();
    const ViewPropsCodec& codec = *flavor().codec;

    // Kotlin builds the view's new props object here, on the committing thread, in one JNI call.
    // The handle is 0 when none of the view's props was set: the new props keep those of
    // `sourceProps`.
    ViewPropsCodec::StageResult staged;
    if (const auto jsiProps = jsiRawProps(rawProps)) {
      facebook::jsi::Runtime& rt = jsiProps->runtime;
      try {
        const int64_t base = sourceProps.staged ? sourceProps.staged->handle() : 0;
        staged = codec.stage(rt, jsiProps->value.asObject(rt), base);
      } catch (const std::exception& error) {
        logLine(std::string("Props of '") + flavor().name + "' were not staged: " + error.what());
        staged = {};
      }
    }
    // PROTOTYPE: props that come as `folly::dynamic`, with no runtime (Reanimated, `setNativeProps`,
    // animations), aren't staged yet and keep the props of `sourceProps`. iOS converts them back to
    // JSI values in a runtime it can use on the current thread.

    // Owned before anything below can throw: the props it is kept for are freed then, and release it.
    StagedViewProps::Shared newStaged =
      staged.handle != 0 ? StagedViewProps::adopt(staged.handle) : sourceProps.staged;

    std::shared_ptr<ExpoViewProps> newProps;
    if (props && staged.onlyOwnProps && (staged.ownProps & ownPropsThatAreBaseProps_) == 0) {
      // The commit sets none of the base view props, so they are those of `sourceProps`: a copy
      // skips the parse, the constructor that converts every base view prop again, and the
      // `folly::dynamic` conversion of the raw props. React sends only the props that changed, so
      // this is the common update of a view whose own props change.
      newProps = std::make_shared<ExpoViewProps>(sourceProps);
#ifdef RN_SERIALIZABLE_STATE
      // What the classic path leaves in the raw props for this commit: nothing, or with accumulated
      // raw props, those of `sourceProps` that the copy already has. Raw props that hold only the
      // handle are kept: the handle is written over below.
      if (!facebook::react::ReactNativeFeatureFlags::enableAccumulatedUpdatesInRawPropsAndroid() &&
          !holdsOnlyTheHandle(newProps->rawProps)) {
        newProps->rawProps = folly::dynamic::object();
      }
#endif
    } else {
      // The classic path: parses the base view props with the parser that the constructor of
      // `ConcreteComponentDescriptor` prepared.
      rawProps.parse(rawPropsParser_);
      newProps = std::make_shared<ExpoViewProps>(context, sourceProps, rawProps);
#ifdef RN_SERIALIZABLE_STATE
      // What Java gets as the view's `ReactStylesDiffMap`: the base view props, and in place of the
      // view's own props the handle of their staged object. The view's props are never turned into
      // `folly::dynamic` and then into a `ReadableNativeMap`.
      newProps->initializeDynamicProps(sourceProps, rawProps, [&codec](const std::string& key) {
        return codec.isOwn(key);
      });
#endif
    }
    newProps->staged = std::move(newStaged);

#ifdef RN_SERIALIZABLE_STATE
    // In every commit, not only the one that changed them: unless RN accumulates raw props, Java gets
    // the raw props of the last `cloneProps` alone, so a handle written only by a commit that never
    // mounts would never reach Java. A commit that leaves them alone shares them with `sourceProps`
    // and sends the handle the view already has, which the view skips.
    // As a double: `ReadableNativeMap` turns every number into one, `INT64` included. Handles stay
    // below 2^53, so they are exact.
    if (newProps->staged) {
      writeHandle(newProps->rawProps, static_cast<double>(newProps->staged->handle()));
    }
#endif
    return newProps;
  }

  const ExpoViewFlavor& ExpoViewComponentDescriptor::flavor() const {
    return *std::static_pointer_cast<const ExpoViewFlavor>(flavor_);
  }
} // namespace expo::modules::v2::react::views
