#pragma once

#include <jni.h>

#include <atomic>
#include <cstddef>

#include <kolibri/Ref.h>
#include <kolibri/defines.h>

#include <expo-modules-v2/objects/InstanceRef.h>
#include <expo-modules-v2/objects/ObjectState.h>
#include <expo-modules-v2/sharedobjects/SharedObjectClassSpec.h>

namespace expo::modules::v2::sharedobjects {
  /**
   * The runtime-agnostic state of one shared object: its instance, its released flag and the
   * memory it reported holding. The export table belongs to the class spec, one for every instance.
   * Every runtime's facade of the instance shares this state, so release is global.
   */
  class SharedObjectState final : public objects::ObjectState {
  public:
    static constexpr Kind kKind = Kind::SharedObject;

    SharedObjectState(
      objects::InstanceRef instance,
      objects::ObjectId::Value objectId,
      const SharedObjectClassSpec& spec,
      size_t additionalMemoryPressure
    );

    ~SharedObjectState() override;

    [[nodiscard]] const SharedObjectClassSpec& spec() const { return *spec_; }

    /**
     * The native memory, in bytes, the instance said it holds beyond its JavaScript facade. Asked
     * once, when the state is made, and charged to every facade so the collector weighs it.
     */
    [[nodiscard]] size_t additionalMemoryPressure() const { return additionalMemoryPressure_; }

    [[nodiscard]] bool released() const { return released_.load(std::memory_order_acquire); }

    /** Calls the class's [index]th function on this instance. */
    facebook::jsi::Value invokeFunction(
      facebook::jsi::Runtime& rt,
      const uint32_t index,
      const facebook::jsi::Value* args,
      const size_t count
    ) const {
      // Borrowing the global ref takes nothing to put back after the call, so this stays a tail
      // call; only an instance in a slot pays for reading it out, off this path. JavaScript that
      // runs before Kotlin is called could release the instance, and the global ref with it, so
      // then the call holds a ref of its own too.
      const descriptor::HostFunctionSpec& function = spec_->functions[index];
      if (const jobject receiver = instance_.global(); receiver != nullptr && !function.mayRunJSBeforeCall()) [[likely]] {
        return function.invoke(rt, receiver, args, count);
      }
      return invokeFunctionHolding(rt, index, args, count);
    }

    [[nodiscard]] facebook::jsi::Value getProperty(facebook::jsi::Runtime& rt, const uint32_t index) const {
      if (const jobject receiver = instance_.global(); receiver != nullptr) [[likely]] {
        return spec_->properties[index].get(rt, receiver);
      }
      return getPropertyHolding(rt, index);
    }

    void setProperty(facebook::jsi::Runtime& rt, const uint32_t index, const facebook::jsi::Value& value) const {
      const descriptor::HostPropertySpec& property = spec_->properties[index];
      if (const jobject receiver = instance_.global(); receiver != nullptr && !property.setter->mayRunJSBeforeCall()) [[likely]] {
        return property.set(rt, receiver, value);
      }
      setPropertyHolding(rt, index, value);
    }

    void release();

  private:
    /**
     * The same three with a local ref to the instance, which lasts for the call even if the instance
     * is released meanwhile. Each promotes an instance in a slot on the way, so the calls after it
     * can take the path above.
     */
    NOINLINE facebook::jsi::Value invokeFunctionHolding(
      facebook::jsi::Runtime& rt,
      uint32_t index,
      const facebook::jsi::Value* args,
      size_t count
    ) const;

    NOINLINE facebook::jsi::Value getPropertyHolding(facebook::jsi::Runtime& rt, uint32_t index) const;

    NOINLINE void setPropertyHolding(
      facebook::jsi::Runtime& rt,
      uint32_t index,
      const facebook::jsi::Value& value
    ) const;

    /** A local ref to the instance, promoted if it is in a slot. Null once released. */
    [[nodiscard]] kolibri::Ref<> holdInstance(JNIEnv* env) const;

    /** Owned by `SharedObjectClassRegistry` for the life of the process. */
    const SharedObjectClassSpec* spec_;

    size_t additionalMemoryPressure_;

    std::atomic<bool> released_{false};
  };
} // namespace expo::modules::v2::sharedobjects
