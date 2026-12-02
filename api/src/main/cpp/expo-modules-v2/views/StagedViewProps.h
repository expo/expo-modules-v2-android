#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>

#include <kolibri/binary/BinaryBuffer.h>

namespace expo::modules::v2::views {
  /**
   * PROTOTYPE. Owns one entry of Kotlin's `ViewPropsStage`: the immutable props object that the
   * committing thread built for one props revision of a view.
   *
   * The Fabric props that carry [handle] own an instance, so the staged props live exactly as long as
   * those Fabric props. When the last owner goes, the handle is queued for release: removing it from
   * the stage needs the JVM, and Fabric frees props on any thread, often in the middle of a commit. The
   * next commit that stages props takes the queued handles to Kotlin in the same JNI call.
   */
  class StagedViewProps final {
  public:
    using Shared = std::shared_ptr<const StagedViewProps>;

    /** Takes ownership of the stage entry [handle]. */
    static Shared adopt(int64_t handle);

    /**
     * Moves up to [max] handles queued for release into [out], each an `i64`. Returns how many it
     * wrote. Safe on any thread.
     */
    static size_t drainReleased(kolibri::binary::BinaryBuffer& out, size_t max);

    explicit StagedViewProps(int64_t handle) : handle_(handle) {}

    ~StagedViewProps();

    StagedViewProps(const StagedViewProps&) = delete;

    StagedViewProps& operator=(const StagedViewProps&) = delete;

    [[nodiscard]] int64_t handle() const { return handle_; }

  private:
    const int64_t handle_;
  };
} // namespace expo::modules::v2::views
