#pragma once

#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <vector>

#include <jni.h>

namespace expo::modules::v2::views {
  /**
   * PROTOTYPE. Takes the encoded props of views from the committing thread to the one worker thread
   * that has Kotlin decode them, so the committing thread never calls into Java.
   *
   * [push] gives the props a handle, copies their bytes into the queue and returns. The worker takes
   * what is queued, in order, and hands it to Kotlin's `ViewPropsQueue.decodeBatch` in as few JNI
   * calls as fit its bridge buffer. Kotlin builds each props object and keeps it in `ViewPropsStage`
   * under its handle. The order matters: the base of an item can be an earlier item that is still
   * queued.
   *
   * A handle is the number of the [push] that made it, from 1. Handles are never reused, so a released
   * handle can never find a newer object, and they stay below 2^53 for any real run (285 years at a
   * million a second), so they are exact as the doubles a `ReadableNativeMap` holds. They grow in
   * queue order, which lets Kotlin tell a handle that is still queued from one that was released: it
   * compares the handle with the last one it decoded.
   *
   * [release] queues a handle whose Fabric props are gone. Released handles travel after the items
   * queued before them, so an item always finds its base, and a handle released before it was decoded
   * is decoded and then dropped.
   *
   * One queue serves the process and is never destroyed: the worker and Fabric's props outlive every
   * runtime. An item holds bytes and the id of its decoder, nothing of the runtime that made it.
   */
  class ViewPropsQueue final {
  public:
    /** What comes before the payload of each item: handle, base, decoder id, entry count, length. */
    static constexpr size_t kItemHeaderSize = 2 * sizeof(int64_t) + 3 * sizeof(int32_t);

    static ViewPropsQueue& shared();

    /**
     * Registers [decoder], a `ViewPropsDecoder`, with Kotlin's end of the queue and returns the id
     * that [push] sends with its items. Starts the worker on the first call.
     *
     * Call on a thread that came from Java: it also resolves the Kotlin method the worker calls, which
     * a thread attached from native code can't find on Android.
     */
    int32_t registerDecoder(JNIEnv* env, jobject decoder);

    /**
     * Queues [count] entries, the [length] bytes at [payload], for the decoder [decoderId] to apply on
     * top of the props of [baseHandle]. Copies the bytes. Returns the handle of the new props, or 0
     * when the payload is too large for the worker's bridge buffer.
     */
    int64_t push(int32_t decoderId, int64_t baseHandle, int32_t count, const uint8_t* payload, size_t length);

    /** Queues [handle] for release. Safe on any thread, attached to the JVM or not. */
    void release(int64_t handle);

    /**
     * Blocks until Kotlin has seen everything queued so far, released handles included. For tests, and
     * never returns while the worker is paused.
     */
    void flush();

    /**
     * Test-only. Stops the worker from taking new items, or lets it go on. Returns once the worker is
     * between batches, so nothing queued later is decoded while it is paused.
     */
    void setPausedForTesting(bool paused);

    ViewPropsQueue(const ViewPropsQueue&) = delete;

    ViewPropsQueue& operator=(const ViewPropsQueue&) = delete;

  private:
    ViewPropsQueue() = default;

    /** The worker thread's body. Never returns. */
    void run();

    /** Hands [items] and then [released] to Kotlin, in as few calls as fit the bridge buffer. */
    static void decode(JNIEnv* env, const std::vector<uint8_t>& items, const std::vector<int64_t>& released);

    std::mutex mutex_;
    /** Wakes the worker. */
    std::condition_variable wake_;
    /** Tells [flush] and [setPausedForTesting] that the worker finished a batch. */
    std::condition_variable idle_;

    /** Queued items, each a header and its payload, in the layout `decodeBatch` reads. */
    std::vector<uint8_t> items_;
    /** Handles queued for release. Kotlin gets them after the items queued before them. */
    std::vector<int64_t> released_;

    int64_t lastHandle_ = 0;
    /** How many items and releases were ever queued, and how many of them Kotlin has seen. */
    uint64_t queued_ = 0;
    uint64_t done_ = 0;

    bool started_ = false;
    /** The worker waits with no timeout, so only a notification wakes it. */
    bool sleeping_ = false;
    /** The worker is handing a batch to Kotlin. */
    bool busy_ = false;
    bool paused_ = false;
  };
} // namespace expo::modules::v2::views
