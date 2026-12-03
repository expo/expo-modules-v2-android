#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

#include <jni.h>
#include <jsi/jsi.h>

#include <kolibri/Ref.h>

#include <expo-modules-v2/descriptor/ExpectedType.h>
#include <expo-modules-v2/descriptor/ViewPropSpec.h>
#include <expo-modules-v2/jni/JViewPropsDecoder.h>

namespace expo::modules::v2::views {
  /**
   * PROTOTYPE. Turns the props of one view type into the immutable props object Kotlin keeps, on the
   * thread that commits them.
   *
   * [stage] encodes the view's own props from a JavaScript props object into the thread's bridge
   * buffer, each with the type the Kotlin decoder declared for it, and hands the bytes to the decoder
   * in one JNI call. The decoder builds the new props object on top of the previous one, keeps it in
   * `ViewPropsStage` and returns its handle. The UI thread later finds the object by that handle, with
   * no JNI call and nothing to decode.
   *
   * Holds no state past construction but the decoder, and in each runtime's data the prop names as
   * property names of that runtime. Safe on any thread attached to the JVM.
   */
  class ViewPropsCodec {
  public:
    /** The tag of an entry that carries a value; one that resets carries no bytes. */
    static constexpr uint8_t kEntryValue = 1;
    static constexpr uint8_t kEntryReset = 0;

    /** At most this many released handles travel with one [stage] call. */
    static constexpr size_t kMaxReleasedPerStage = 256;

    /** What [stage] did with one props object. */
    struct StageResult {
      /** The handle of the new props, or 0 when no prop of the view changed. */
      int64_t handle = 0;

      /**
       * Whether every key of the props object is one of the view's own props, so the commit sets no
       * base view prop (an empty object counts). False when staging failed.
       */
      bool onlyOwnProps = false;

      /** The own props that the props object has a key for, one bit for each prop index. */
      uint64_t ownProps = 0;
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
     * for a view that has none yet). `null` and `undefined` reset a prop to its default; a value that
     * doesn't encode changes nothing. Returns the handle of the new props, 0 when no prop changed so
     * the caller keeps the base, and whether the object holds only the view's own props.
     *
     * The payload the decoder reads from the bridge buffer:
     *
     *   base: i64, count: i32, count x { index: u8, tag: u8, [value] },
     *   released: i32, released x handle: i64
     *
     * where `value`, present when `tag` is [kEntryValue], is the prop's value in the binary format its
     * Kotlin converter reads, and `released` are stage entries whose Fabric props are gone.
     */
    [[nodiscard]] StageResult stage(
      facebook::jsi::Runtime& rt,
      const facebook::jsi::Object& props,
      int64_t baseHandle
    ) const;

  private:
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
    // Keys view into the names in `props_`, which never changes after construction.
    std::unordered_map<std::string_view, size_t> indexes_;
    kolibri::GlobalRef<JViewPropsDecoder> decoder_;
    /** The key of [RuntimeNames] in the runtime data, one for each codec. */
    facebook::jsi::UUID runtimeDataId_;
  };
} // namespace expo::modules::v2::views
