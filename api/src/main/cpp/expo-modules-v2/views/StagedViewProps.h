#pragma once

#include <cstdint>
#include <memory>

namespace expo::modules::v2::views {
  /**
   * PROTOTYPE. Owns one entry of Kotlin's `ViewPropsStage`: the immutable props object that the worker
   * thread builds for one props revision of a view.
   *
   * The Fabric props that carry [handle] own an instance, so the staged props live exactly as long as
   * those Fabric props. When the last owner goes, the handle is queued for release in the
   * [ViewPropsQueue]: removing it from the stage needs the JVM, and Fabric frees props on any thread,
   * often in the middle of a commit. The worker releases it after the items queued before it, also
   * when the props were never decoded.
   */
  class StagedViewProps final {
  public:
    using Shared = std::shared_ptr<const StagedViewProps>;

    /** Takes ownership of the stage entry [handle]. */
    static Shared adopt(int64_t handle);

    explicit StagedViewProps(int64_t handle) : handle_(handle) {}

    ~StagedViewProps();

    StagedViewProps(const StagedViewProps&) = delete;

    StagedViewProps& operator=(const StagedViewProps&) = delete;

    [[nodiscard]] int64_t handle() const { return handle_; }

  private:
    const int64_t handle_;
  };
} // namespace expo::modules::v2::views
