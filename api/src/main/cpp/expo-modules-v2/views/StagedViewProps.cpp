#include <expo-modules-v2/views/StagedViewProps.h>

#include <expo-modules-v2/views/ViewPropsQueue.h>

namespace expo::modules::v2::views {
  StagedViewProps::Shared StagedViewProps::adopt(const int64_t handle) {
    return std::make_shared<const StagedViewProps>(handle);
  }

  StagedViewProps::~StagedViewProps() {
    ViewPropsQueue::shared().release(handle_);
  }
} // namespace expo::modules::v2::views
