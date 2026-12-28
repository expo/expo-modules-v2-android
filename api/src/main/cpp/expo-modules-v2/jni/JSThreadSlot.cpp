#include <expo-modules-v2/jni/JSThreadSlot.h>

namespace expo::modules::v2 {
  namespace {
    /** Taken before the slot is filled in and freed after it is emptied, so one thread writes it at a time. */
    std::atomic<bool> taken{false};
  } // namespace

  void JSThreadSlot::claim() {
    // Read first, so another thread that calls in a lot does not keep writing the flag.
    if (taken.load(std::memory_order_relaxed) || taken.exchange(true, std::memory_order_acquire)) {
      return;
    }

    // A thread pointer is reused once its thread is gone, as when React Native reloads and starts
    // a new JS thread, so the slot has to be given up before that.
    struct Release {
      bool owns = false;

      ~Release() {
        if (owns) {
          owner_.store(nullptr, std::memory_order_relaxed);
          taken.store(false, std::memory_order_release);
        }
      }
    };

    env_ = kolibri::getEnv();
    // Before `release`, which is destroyed first then: the slot never outlives the buffer.
    buffer_ = &kolibri::binary::BinaryBuffer::shared();
    thread_local Release release;
    release.owns = true;
    owner_.store(self(), std::memory_order_relaxed);
  }
} // namespace expo::modules::v2
