#include <expo-modules-v2/views/StagedViewProps.h>

#include <algorithm>
#include <mutex>
#include <vector>

namespace expo::modules::v2::views {
  namespace {
    /** Handles whose owners are gone, waiting for the next commit to take them to Kotlin. */
    struct ReleaseQueue {
      std::mutex mutex;
      std::vector<int64_t> handles;
    };

    // Leaked on purpose: Fabric can free props on threads that outlive static destruction.
    ReleaseQueue& releaseQueue() {
      static auto* instance = new ReleaseQueue();
      return *instance;
    }
  } // namespace

  StagedViewProps::Shared StagedViewProps::adopt(const int64_t handle) {
    return std::make_shared<const StagedViewProps>(handle);
  }

  StagedViewProps::~StagedViewProps() {
    ReleaseQueue& queue = releaseQueue();
    std::lock_guard lock(queue.mutex);
    queue.handles.push_back(handle_);
  }

  size_t StagedViewProps::drainReleased(kolibri::binary::BinaryBuffer& out, const size_t max) {
    ReleaseQueue& queue = releaseQueue();
    std::lock_guard lock(queue.mutex);
    const size_t count = std::min(max, queue.handles.size());
    if (count == 0) {
      return 0;
    }
    // The newest handles: the oldest wait for the next commit, which drains the rest.
    const auto first = queue.handles.end() - static_cast<std::ptrdiff_t>(count);
    out.writeBytes(&*first, count * sizeof(int64_t));
    queue.handles.erase(first, queue.handles.end());
    return count;
  }
} // namespace expo::modules::v2::views
