#include <expo-modules-v2/views/ViewPropsQueue.h>

#include <algorithm>
#include <chrono>
#include <cstring>
#include <exception>
#include <string>
#include <thread>

#include <pthread.h>

#if defined(__ANDROID__)
#include <sys/resource.h>
#include <unistd.h>
#endif

#include <kolibri/binary/BinaryBuffer.h>
#include <kolibri/binary/BinaryFormat.h>
#include <kolibri/env.h>

#include <expo-modules-v2/jni/JViewPropsQueue.h>
#include <expo-modules-v2/utils/Log.h>

namespace expo::modules::v2::views {
  namespace {
    using kolibri::binary::kBufferCapacity;

    /** Where an item's header keeps the length of its payload. */
    constexpr size_t kLengthOffset = 2 * sizeof(int64_t) + 2 * sizeof(int32_t);

    /**
     * After its last item the worker checks the queue this often, this many times, before it sleeps
     * for good. A commit stages many views a few microseconds apart: while the worker checks by itself,
     * the committing thread doesn't pay for a wake-up with each of them. On a POCO X3 Pro about 1% of
     * pushes woke the worker; with no checks, about 70% did, and a commit of 100 views took 1.5 ms
     * longer on the JS thread.
     */
    constexpr auto kLingerSlice = std::chrono::microseconds(200);
    constexpr int kLingerSlices = 10;

    /** This many queued releases wake a sleeping worker. Fewer wait for the next item. */
    constexpr size_t kReleasesThatWake = 256;

#if defined(__ANDROID__)
    /**
     * The worker's nice value: Android's `THREAD_PRIORITY_DISPLAY`, as for threads that frames wait
     * for. The UI thread waits for the worker when it mounts props that are still queued. In the
     * benchmarks it never had to, so this changed no measured time: it bounds the wait under load.
     */
    constexpr int kWorkerNice = -4;
#endif

    /** A queue buffer that grew past this is freed once it is empty, not kept for the next batch. */
    constexpr size_t kKeptCapacity = 1024 * 1024;

    template<typename T>
    void recycle(std::vector<T>& buffer) {
      if (buffer.capacity() * sizeof(T) > kKeptCapacity) {
        std::vector<T>().swap(buffer);
      } else {
        buffer.clear();
      }
    }

    void nameThisThread() {
      // 15 characters, the most Linux keeps.
#if defined(__APPLE__)
      pthread_setname_np("expo-view-props");
#else
      pthread_setname_np(pthread_self(), "expo-view-props");
#endif
    }
  } // namespace

  // Leaked on purpose: the worker never ends, and Fabric can free props on threads that outlive
  // static destruction.
  ViewPropsQueue& ViewPropsQueue::shared() {
    static auto* instance = new ViewPropsQueue();
    return *instance;
  }

  int32_t ViewPropsQueue::registerDecoder(JNIEnv* env, jobject decoder) {
    JViewPropsQueue::resolve(env);
    const int32_t id = JViewPropsQueue::registerDecoder(env, decoder);

    std::lock_guard lock(mutex_);
    if (!started_) {
      std::thread([this] { run(); }).detach();
      started_ = true;
    }
    return id;
  }

  int64_t ViewPropsQueue::push(
    const int32_t decoderId,
    const int64_t baseHandle,
    const int32_t count,
    const uint8_t* payload,
    const size_t length
  ) {
    if (length > kBufferCapacity - kItemHeaderSize) {
      logLine("View props were not applied: " + std::to_string(length) + " bytes do not fit in the bridge buffer");
      return 0;
    }
    const auto payloadLength = static_cast<int32_t>(length);

    int64_t handle;
    bool wake;
    {
      std::lock_guard lock(mutex_);
      handle = ++lastHandle_;

      uint8_t header[kItemHeaderSize];
      std::memcpy(header, &handle, sizeof(handle));
      std::memcpy(header + sizeof(int64_t), &baseHandle, sizeof(baseHandle));
      std::memcpy(header + 2 * sizeof(int64_t), &decoderId, sizeof(decoderId));
      std::memcpy(header + 2 * sizeof(int64_t) + sizeof(int32_t), &count, sizeof(count));
      std::memcpy(header + kLengthOffset, &payloadLength, sizeof(payloadLength));
      items_.insert(items_.end(), header, header + kItemHeaderSize);
      items_.insert(items_.end(), payload, payload + length);

      queued_++;
      wake = sleeping_;
      sleeping_ = false;
    }
    if (wake) {
      wake_.notify_one();
    }
    return handle;
  }

  void ViewPropsQueue::release(const int64_t handle) {
    bool wake = false;
    {
      std::lock_guard lock(mutex_);
      released_.push_back(handle);
      queued_++;
      // Nobody waits for a release. A few of them go with the next item; many free memory now.
      if (sleeping_ && released_.size() >= kReleasesThatWake) {
        sleeping_ = false;
        wake = true;
      }
    }
    if (wake) {
      wake_.notify_one();
    }
  }

  void ViewPropsQueue::flush() {
    std::unique_lock lock(mutex_);
    if (!started_) {
      return;
    }
    const uint64_t target = queued_;
    sleeping_ = false;
    wake_.notify_one();
    idle_.wait(lock, [&] { return done_ >= target; });
  }

  void ViewPropsQueue::setPausedForTesting(const bool paused) {
    std::unique_lock lock(mutex_);
    paused_ = paused;
    sleeping_ = false;
    wake_.notify_one();
    if (paused) {
      idle_.wait(lock, [&] { return !busy_; });
    }
  }

  void ViewPropsQueue::run() {
    nameThisThread();
    // Attaches the thread to the JVM, as a daemon, for the life of the process.
    JNIEnv* env = kolibri::getEnv();
#if defined(__ANDROID__)
    // After the attach, which can set the priority of the thread. A failure leaves the default.
    setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), kWorkerNice);
#endif

    // The buffers swap with the queue's on each batch, so both sides keep their capacity.
    std::vector<uint8_t> items;
    std::vector<int64_t> released;
    int lingered = 0;

    std::unique_lock lock(mutex_);
    for (;;) {
      if (paused_) {
        wake_.wait(lock);
        continue;
      }
      if (items_.empty() && released_.empty()) {
        if (lingered < kLingerSlices) {
          lingered++;
          wake_.wait_for(lock, kLingerSlice);
        } else {
          sleeping_ = true;
          wake_.wait(lock);
          sleeping_ = false;
        }
        continue;
      }
      lingered = 0;

      items.swap(items_);
      released.swap(released_);
      const uint64_t taken = queued_;
      busy_ = true;
      lock.unlock();

      decode(env, items, released);
      recycle(items);
      recycle(released);

      lock.lock();
      busy_ = false;
      done_ = taken;
      idle_.notify_all();
    }
  }

  void ViewPropsQueue::decode(
    JNIEnv* env,
    const std::vector<uint8_t>& items,
    const std::vector<int64_t>& released
  ) {
    // The worker's own bridge buffer: nothing else runs on this thread.
    kolibri::binary::BinaryBuffer& out = kolibri::binary::BinaryBuffer::shared();
    size_t itemsAt = 0;
    size_t releasedAt = 0;
    while (itemsAt < items.size() || releasedAt < released.size()) {
      out.clear();

      // As many whole items as fit. [push] takes none that doesn't fit an empty buffer.
      jint itemCount = 0;
      while (itemsAt < items.size()) {
        int32_t length;
        std::memcpy(&length, items.data() + itemsAt + kLengthOffset, sizeof(length));
        const size_t size = kItemHeaderSize + static_cast<size_t>(length);
        if (size > kBufferCapacity - out.size()) {
          break;
        }
        out.writeBytes(items.data() + itemsAt, size);
        itemsAt += size;
        itemCount++;
      }

      // The released handles go after the last item: an item can build on a handle released after it.
      size_t releasedCount = 0;
      if (itemsAt == items.size()) {
        releasedCount = std::min(released.size() - releasedAt, (kBufferCapacity - out.size()) / sizeof(int64_t));
        out.writeBytes(released.data() + releasedAt, releasedCount * sizeof(int64_t));
        releasedAt += releasedCount;
      }

      try {
        JViewPropsQueue::decodeBatch(env, itemCount, static_cast<jint>(releasedCount), static_cast<jint>(out.size()));
      } catch (const std::exception& error) {
        // Kotlin catches what a decoder throws, so this is not expected. The UI thread gives up on
        // these handles after its timeout.
        logLine(std::string("View props were not decoded: ") + error.what());
      } catch (...) {
        logLine("View props were not decoded");
      }
    }
  }
} // namespace expo::modules::v2::views
