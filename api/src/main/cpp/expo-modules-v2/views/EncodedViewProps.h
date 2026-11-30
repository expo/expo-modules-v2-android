#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <utility>
#include <vector>

#include <kolibri/binary/BinaryBuffer.h>

namespace expo::modules::v2::views {
  /**
   * PROTOTYPE. The view's own props of one props revision, each encoded in the bridge's binary format
   * by the thread that committed them. Immutable: an update makes a new instance, which copies the
   * bytes of the props it didn't change.
   *
   * One instance is one allocation: the object, then the revision, the state and the bytes of each
   * prop. The UI thread reads an instance the JS thread has just written, so its memory is cold there;
   * keeping it in one block keeps a mount to a few cache lines. A prop larger than
   * [kSharedThreshold] is the exception: its bytes live in a buffer of their own, which the next
   * instances share while the prop doesn't change, so a commit doesn't copy them.
   *
   * The props object Fabric gives Java carries only this object's [handle]. When the UI thread mounts
   * the props, [writeChangesOf] finds the object by its handle and writes the changed props. The table
   * that resolves handles doesn't own the instances, so an instance lives exactly as long as the Fabric
   * props that own it: when a handle no longer resolves, a later commit replaced those props, and the
   * mount item of that commit carries the newer handle.
   */
  class EncodedViewProps final {
  public:
    using Shared = std::shared_ptr<const EncodedViewProps>;

    /** The tag of an entry that carries a value; one that resets carries no bytes. */
    static constexpr uint8_t kEntryValue = 1;
    static constexpr uint8_t kEntryReset = 0;

    /** Props larger than this many bytes get a buffer of their own, shared between commits. */
    static constexpr size_t kSharedThreshold = 1024;

    /** One prop that an update changes: a reset to its default, or its new value's bytes. */
    struct Change {
      size_t index;
      bool reset;
      const uint8_t* bytes;
      size_t size;
    };

    /**
     * Makes the props that follow [previous] (null for a view's first props) with [changes], all in
     * [revision], and registers them under a new handle. A view has [propCount] props.
     */
    static Shared create(
      const EncodedViewProps* previous,
      size_t propCount,
      int64_t revision,
      const Change* changes,
      size_t changeCount
    );

    /**
     * Writes the props of [handle] whose revision differs from [mounted] into [out], as
     * [writeChanges] does. Returns the number of entries, or -1 when the handle no longer resolves.
     * Safe on any thread.
     */
    static int64_t writeChangesOf(
      int64_t handle,
      kolibri::binary::BinaryBuffer& out,
      const int64_t* mounted,
      size_t mountedCount
    );

    /** A new revision, unique across every view and every update. */
    static int64_t nextRevision();

    ~EncodedViewProps();

    EncodedViewProps(const EncodedViewProps&) = delete;

    EncodedViewProps& operator=(const EncodedViewProps&) = delete;

    [[nodiscard]] int64_t handle() const { return handle_; }

    [[nodiscard]] size_t propCount() const { return propCount_; }

    [[nodiscard]] int64_t revisionAt(size_t index) const;

    /**
     * Writes the props whose revision differs from [mounted] (the revisions the view has, one per prop,
     * or null for a view that has none) into [out], from its current size:
     *
     *   count: i32, count x { index: i32, revision: i64, tag: u8, [value] }
     *
     * where `value`, present when `tag` is [kEntryValue], is the prop's value in the binary format the
     * prop's Kotlin converter reads with `readFromBuffer`. Returns the number of entries.
     */
    size_t writeChanges(kolibri::binary::BinaryBuffer& out, const int64_t* mounted, size_t mountedCount) const;

  private:
    /** What a prop holds: never set, a value, or a reset to its default. */
    enum State : uint8_t { kUnset = 0, kValue = 1, kReset = 2, kSharedValue = 3 };

    using SharedBytes = std::shared_ptr<const std::vector<uint8_t>>;

    EncodedViewProps(int64_t handle, size_t propCount) : handle_(handle), propCount_(propCount) {}

    // The block after the object: `revisions: i64[n], offsets: u32[n + 1], states: u8[n], bytes`.
    [[nodiscard]] const uint8_t* block() const { return reinterpret_cast<const uint8_t*>(this + 1); }
    [[nodiscard]] uint8_t* block() { return reinterpret_cast<uint8_t*>(this + 1); }
    [[nodiscard]] static size_t offsetsAt(size_t n) { return n * sizeof(int64_t); }
    [[nodiscard]] static size_t statesAt(size_t n) { return offsetsAt(n) + (n + 1) * sizeof(uint32_t); }
    [[nodiscard]] static size_t bytesAt(size_t n) { return statesAt(n) + n; }

    [[nodiscard]] uint32_t offsetAt(size_t index) const;
    [[nodiscard]] State stateAt(size_t index) const { return static_cast<State>(block()[statesAt(propCount_) + index]); }
    [[nodiscard]] const uint8_t* bytes() const { return block() + bytesAt(propCount_); }

    /** The buffer of the prop at [index], whose state is [kSharedValue]. */
    [[nodiscard]] const SharedBytes& sharedAt(size_t index) const;

    const int64_t handle_;
    const size_t propCount_;
    /** The props in buffers of their own, by prop index. Few: only props above the threshold. */
    std::vector<std::pair<size_t, SharedBytes>> shared_;
  };
} // namespace expo::modules::v2::views
