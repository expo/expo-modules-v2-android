#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

#include <jni.h>

namespace expo::modules::v2::views {
  /**
   * The props a thread staged for the commit it is building, encoded but not yet decoded in Kotlin
   * (`io.github.expo.modules.v2.views.ViewPropsBatch`).
   *
   * A JNI call into Kotlin for every view a commit stages switches the thread between the JS engine,
   * React Native's C++ and ART once per view, which on ART costs far more than the call's own work:
   * the whole thread runs at a lower instructions-per-cycle. A batch takes one call for many views.
   *
   * Each staged view gets a handle reserved in Kotlin up front, so the commit carries its final handle
   * at once; [flush] fills them all before the commit mounts. Releases are held until then: a record
   * may build on props a later one replaces.
   */
  class ViewPropsBatch {
  public:
    /** The batch of the calling thread. */
    static ViewPropsBatch& current();

    /** Caches the Kotlin class and its methods. From `JNI_OnLoad`. */
    static void registerNatives(JNIEnv* env);

    /** The batch id of [decoder], a `ViewPropsDecoder`, or -1 when it doesn't decode in batches. */
    static int32_t registerDecoder(JNIEnv* env, jobject decoder);

    /** A reserved handle for the next record. */
    int64_t takeHandle(JNIEnv* env);

    void append(int32_t decoderId, int64_t baseHandle, int64_t target, const uint8_t* payload, size_t length);

    [[nodiscard]] bool empty() const { return records_ == 0; }

    /** Decodes every pending record, in order, then releases the handles queued for release. */
    void flush(JNIEnv* env);

  private:
    std::vector<uint8_t> bytes_;
    size_t records_ = 0;
    std::vector<int64_t> handles_;
  };

  /** Flushes the calling thread's batch, when it has one. Safe to call anywhere on a JVM thread. */
  void flushPendingViewProps();
} // namespace expo::modules::v2::views
