#include "FlushViewPropsOnCommit.h"

#include <exception>
#include <memory>
#include <string>

#include <react/renderer/uimanager/UIManager.h>
#include <react/renderer/uimanager/UIManagerBinding.h>
#include <react/renderer/uimanager/UIManagerCommitHook.h>

#include <expo-modules-v2/utils/Log.h>
#include <expo-modules-v2/views/ViewPropsBatch.h>

namespace expo::modules::v2::react::views {
  namespace {
    namespace rn = facebook::react;

    /** Decodes the committing thread's batch of staged props before the commit goes on to mount. */
    class FlushViewPropsOnCommit final : public rn::UIManagerCommitHook {
    public:
      void commitHookWasRegistered(const rn::UIManager&) noexcept override {}

      void commitHookWasUnregistered(const rn::UIManager&) noexcept override {}

      rn::RootShadowNode::Unshared shadowTreeWillCommit(
        const rn::ShadowTree&,
        const rn::RootShadowNode::Shared&,
        const rn::RootShadowNode::Unshared& newRootShadowNode,
        const rn::ShadowTreeCommitOptions&
      ) noexcept override {
        try {
          v2::views::flushPendingViewProps();
        } catch (const std::exception& error) {
          logLine(std::string("Batched view props were not decoded: ") + error.what());
        }
        return newRootShadowNode;
      }
    };

    // Never unregistered, so it outlives every UIManager it is registered with.
    FlushViewPropsOnCommit hook;

    /** The runtime data that marks a runtime whose UIManager has the hook: 6578706f-7632-1000-8000-c0331700f1a5. */
    const facebook::jsi::UUID kHookedId{0x6578706f, 0x7632, 0x1000, 0x8000, 0xc0331700f1a5};
  } // namespace

  bool ensureFlushOnCommit(facebook::jsi::Runtime& rt) {
    // By the runtime, not the UIManager: a reloaded instance has a new runtime and a new UIManager,
    // which may come at the address of the old one.
    if (rt.getRuntimeData(kHookedId)) {
      return true;
    }
    const std::shared_ptr<rn::UIManagerBinding> binding = rn::UIManagerBinding::getBinding(rt);
    if (!binding) {
      return false;
    }
    binding->getUIManager().registerCommitHook(hook);
    rt.setRuntimeData(kHookedId, std::make_shared<bool>(true));
    return true;
  }
} // namespace expo::modules::v2::react::views
