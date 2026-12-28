#pragma once

#include <atomic>

#include <jni.h>

#include <kolibri/binary/BinaryBuffer.h>
#include <kolibri/defines.h>
#include <kolibri/env.h>

namespace expo::modules::v2 {
  /**
   * The thread-locals every call from JavaScript needs - the thread's `JNIEnv` and its binary
   * buffer - kept where the JS thread finds them without a thread-local lookup.
   *
   * Android before API 29 has no native thread-locals, so a library that supports it gets emulated
   * ones: a function call and a `pthread_getspecific` per access, several times in a call that
   * takes half a microsecond. This is one slot instead, for the first thread that calls in, which
   * recognizes itself by its thread pointer - a register. Any other thread, such as a worklet
   * runtime's, uses the thread-locals as before.
   */
  class JSThreadSlot {
  public:
    [[nodiscard]] ALWAYS_INLINE static JNIEnv* env() {
      if (isOwner()) [[likely]] {
        return env_;
      }
      if (self() != nullptr) {
        claim();
      }
      return kolibri::getEnv();
    }

    [[nodiscard]] ALWAYS_INLINE static kolibri::binary::BinaryBuffer& buffer() {
      if (isOwner()) [[likely]] {
        return *buffer_;
      }
      return kolibri::binary::BinaryBuffer::shared();
    }

  private:
    /** This thread's identity, or null where reading it is not a single instruction. */
    [[nodiscard]] ALWAYS_INLINE static void* self() {
#if defined(__ANDROID__) && defined(__aarch64__)
      return __builtin_thread_pointer();
#else
      return nullptr;
#endif
    }

    [[nodiscard]] ALWAYS_INLINE static bool isOwner() {
      void* const thread = self();
      // Relaxed is enough: only the owner finds itself here, and it wrote the slot itself.
      return thread != nullptr && owner_.load(std::memory_order_relaxed) == thread;
    }

    /** Takes the slot for this thread, unless another one has it. */
    static void claim();

    static inline std::atomic<void*> owner_{nullptr};
    static inline JNIEnv* env_ = nullptr;
    static inline kolibri::binary::BinaryBuffer* buffer_ = nullptr;
  };
} // namespace expo::modules::v2
