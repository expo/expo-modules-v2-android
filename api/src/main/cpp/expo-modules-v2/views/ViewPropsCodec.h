#pragma once

#include <array>
#include <atomic>
#include <functional>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

#include <jni.h>
#include <jsi/jsi.h>

#include <kolibri/Ref.h>
#include <kolibri/binary/BinaryBuffer.h>

#include <expo-modules-v2/Config.h>
#include <expo-modules-v2/descriptor/ViewPropSpec.h>
#include <expo-modules-v2/jni/JViewPropsDecoder.h>

namespace expo::modules::v2::views {
  /** A set of props, one bit for each prop index. Words past the view's own count stay zero. */
  using PropMask = std::array<uint64_t, config::kViewPropsMaskWords>;

  /**
   * Turns the props of one view type into the immutable props object Kotlin keeps, on the
   * thread that commits them.
   *
   * [stage] converts the view's own props from a JavaScript props object and calls the Kotlin
   * decoder's `decode` method once, with the same four arguments for every view:
   *
   *   decode(baseHandle: J, payloadLength: I, releasedCount: I, mode: I): J
   *
   * Everything else is in the committing thread's bridge buffer, so the call costs the same for a view
   * of 8 props as for one of 1,000, and only the props the commit sets are written:
   *
   *   releasedCount x handle: i64
   *   setProps: words x u64, resetProps: words x u64
   *   for each prop in setProps, in index order, by the prop's wire kind:
   *     raw       a scalar, nullable or not, in its natural width (bool u8, int/float 4,
   *               long/double 8); null never crosses, it is a reset
   *     buffered  { length: i32, value }, in the binary format of the prop's Kotlin converter
   *     object    nothing: the value is the next element of the thread's object array
   *
   * `mode` is `objectCount << 1 | slow`. In the slow mode, taken when the buffer is in use or the
   * props don't fit it, every value is an element of the object array, the masks are a `long[]`
   * element before them, and the buffer holds only the released handles. `decode` builds the new
   * props object on top of the previous one, keeps it in `ViewPropsStage` and returns its handle.
   * The UI thread later finds the object by that handle, with no JNI call and nothing to decode.
   *
   * Holds no state past construction but the decoder, and in each runtime's data the prop names as
   * property names of that runtime. Safe on any thread attached to the JVM.
   */
  class ViewPropsCodec {
  public:
    /** The name and JNI signature of the decoder's method that [stage] calls. */
    static constexpr const char* kDecodeMethod = "decode";
    static constexpr const char* kDecodeSignature = "(JIII)J";

    /** The bit of `mode` that marks the slow mode. */
    static constexpr jint kSlowMode = 1;

    /** At most this many released handles travel with one [stage] call. */
    static constexpr size_t kMaxReleasedPerStage = 256;

    /** How a prop's value crosses. MUST match `ViewPropsDecoder.WIRE_*` in Kotlin. */
    enum class Wire : uint8_t { BOOLEAN, INT, LONG, FLOAT, DOUBLE, BUFFERED, OBJECT };

    /** What [stage] did with one props object. */
    struct StageResult {
      /** The handle of the new props, or 0 when no prop of the view changed. */
      int64_t handle = 0;

      /**
       * Whether every key of the props object is one of the view's own props, so the commit sets no
       * base view prop (an empty object counts). False when staging failed.
       */
      bool onlyOwnProps = false;

      /** The own props that the props object has a key for. */
      PropMask ownProps{};
    };

    /** How [stage] stages. */
    struct StageOptions {
      /**
       * Decode in the calling thread's batch (`ViewPropsBatch`) when the decoder can: the result's
       * handle is then reserved, and filled by the batch's next flush, which must come before
       * anything reads it. Otherwise they are staged at once: when the decoder doesn't decode in
       * batches, and for a commit that sets a prop crossing as a JNI object or needing the slow mode.
       */
      bool batch = false;
    };

    /** Describes and stages the props of [decoder], a `ViewPropsDecoder`. */
    ViewPropsCodec(JNIEnv* env, jobject decoder);

    ViewPropsCodec(const ViewPropsCodec&) = delete;
    ViewPropsCodec& operator=(const ViewPropsCodec&) = delete;

    [[nodiscard]] size_t propCount() const { return props_.size(); }

    [[nodiscard]] const std::string& nameAt(size_t index) const { return props_[index].name; }

    /** The index of the prop named [name], or nullopt when it isn't one of the view's props. */
    [[nodiscard]] std::optional<size_t> indexOf(std::string_view name) const;

    /** Whether [name] is one of the view's own props, which never travel in the raw props. */
    [[nodiscard]] bool isOwn(std::string_view name) const { return indexes_.contains(name); }

    /**
     * Stages the view's own props that [props] sets, on top of the props staged under [baseHandle] (0
     * for a view that has none yet). `null` and `undefined` reset a prop to its default. A value that
     * doesn't convert changes only its own prop. Returns the handle of the new props, 0 when no prop
     * changed so the caller keeps the base, and whether the object holds only the view's own props.
     */
    [[nodiscard]] StageResult stage(
      facebook::jsi::Runtime& rt,
      const facebook::jsi::Object& props,
      int64_t baseHandle,
      const StageOptions& options
    ) const;

    [[nodiscard]] StageResult stage(
      facebook::jsi::Runtime& rt,
      const facebook::jsi::Object& props,
      int64_t baseHandle
    ) const;

    /** Gives the value of the prop at an index, which [stageDeferred] and [stagePresent] read once. */
    using ValueOf = std::function<const facebook::jsi::Value&(size_t index)>;

    /** What [stageDeferred] returns when it can't defer, and the caller has to stage at once. */
    static constexpr int64_t kNotDeferred = -1;

    /**
     * Stages the props of [present], whose values [valueOf] gives, on top of the props staged under
     * [baseHandle], as [stage] does, but encodes them into the calling thread's `ViewPropsBatch` and
     * returns a reserved handle that the batch's next flush fills, before the commit mounts. Returns 0
     * when no prop changes, and [kNotDeferred] when the decoder can't decode in batches or the props
     * need the slow mode: stage them at once then.
     */
    [[nodiscard]] int64_t stageDeferred(
      facebook::jsi::Runtime& rt,
      const PropMask& present,
      const ValueOf& valueOf,
      int64_t baseHandle
    ) const;

  private:
    /** The decoder's batch id: -2 until asked, -1 when it can't decode in batches. */
    mutable std::atomic<int32_t> batchId_{-2};

    /**
     * Writes one prop's value to [out] in its wire kind. Throws `BufferOverflow` when it doesn't fit, and
     * for a prop that crosses as a JNI object.
     */
    void encodeFast(
      facebook::jsi::Runtime& rt,
      size_t index,
      const facebook::jsi::Value& value,
      kolibri::binary::BinaryBuffer& out
    ) const;

    /** Stages the props of [present], in one call to `decode`, and returns the new handle or 0. */
    int64_t stagePresent(
      facebook::jsi::Runtime& rt,
      const PropMask& present,
      const ValueOf& valueOf,
      int64_t baseHandle
    ) const;

    /** The names of [props_] as property names of one runtime. */
    struct RuntimeNames {
      std::vector<facebook::jsi::PropNameID> ids;
    };

    /**
     * The names of [props_] in [rt], made on the first call for that runtime. They are kept as data of
     * the runtime, so they are freed with it, while it can still free them.
     */
    std::shared_ptr<const RuntimeNames> namesIn(facebook::jsi::Runtime& rt) const;

    /** The index of the prop named [name], read in place, without a `std::string` for short ASCII names. */
    std::optional<size_t> indexOf(facebook::jsi::Runtime& rt, const facebook::jsi::String& name) const;

    std::vector<descriptor::ViewPropSpec> props_;
    /** How each prop crosses, by prop index. */
    std::vector<Wire> wires_;
    /** How many words of a [PropMask] the view's props use. */
    size_t words_ = 0;
    // Keys view into the names in `props_`, which never changes after construction.
    std::unordered_map<std::string_view, size_t> indexes_;
    kolibri::GlobalRef<JViewPropsDecoder> decoder_;
    /** The decoder's `decode` method. */
    jmethodID decode_ = nullptr;
    /** The key of [RuntimeNames] in the runtime data, one for each codec. */
    facebook::jsi::UUID runtimeDataId_;
  };
} // namespace expo::modules::v2::views
