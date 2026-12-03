#pragma once

#include <cstddef>
#include <cstdint>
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
   * PROTOTYPE. Turns the props of one view type into the immutable props object Kotlin keeps, without
   * a call into Java on the thread that commits them.
   *
   * [stage] encodes the view's own props from a JavaScript props object into the thread's bridge
   * buffer, each with the type the Kotlin decoder declared for it, and copies the bytes into the
   * [ViewPropsQueue], which gives them a handle. A worker thread has the decoder build the new props
   * object on top of the previous one and keep it in `ViewPropsStage` under that handle. The UI thread
   * later finds the object by the handle, with no JNI call and, unless the worker is behind, nothing to
   * wait for.
   *
   * Holds no state past construction, and [stage] is safe on any thread that owns the runtime.
   */
  class ViewPropsCodec {
  public:
    /** The tag of an entry that carries a value; one that resets carries no bytes. */
    static constexpr uint8_t kEntryValue = 1;
    static constexpr uint8_t kEntryReset = 0;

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

    /**
     * Describes and stages the props of [decoder], a `ViewPropsDecoder`. Call on a thread that came
     * from Java: see `ViewPropsQueue::registerDecoder`.
     */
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
     * The handle is known before Kotlin sees the props: the queue makes it. The props object exists
     * once the worker has decoded the payload:
     *
     *   count x { index: u8, tag: u8, [value] }
     *
     * where `value`, present when `tag` is [kEntryValue], is the prop's value in the binary format its
     * Kotlin converter reads. The base handle and the entry count travel in the item's header.
     */
    [[nodiscard]] StageResult stage(
      facebook::jsi::Runtime& rt,
      const facebook::jsi::Object& props,
      int64_t baseHandle
    ) const;

  private:
    std::vector<descriptor::ViewPropSpec> props_;
    // Keys view into the names in `props_`, which never changes after construction.
    std::unordered_map<std::string_view, size_t> indexes_;
    /** What the queue's items carry for Kotlin to find the decoder. */
    int32_t decoderId_;
  };
} // namespace expo::modules::v2::views
