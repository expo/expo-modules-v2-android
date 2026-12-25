#include <expo-modules-v2/sharedobjects/SharedObjectState.h>

#include <utility>

#include <kolibri/env.h>

#include <expo-modules-v2/jni/JExpoTypes.h>

namespace expo::modules::v2::sharedobjects {
  SharedObjectState::SharedObjectState(
    objects::InstanceRef instance,
    const objects::ObjectId::Value objectId,
    const SharedObjectClassSpec& spec,
    const size_t additionalMemoryPressure
  ) : ObjectState(kKind, objectId, std::move(instance)),
      spec_(&spec),
      additionalMemoryPressure_(additionalMemoryPressure) {
  }

  SharedObjectState::~SharedObjectState() {
    release();
  }

  facebook::jsi::Value SharedObjectState::invokeFunctionHolding(
    facebook::jsi::Runtime& rt,
    const uint32_t index,
    const facebook::jsi::Value* args,
    const size_t count
  ) const {
    const kolibri::Ref<> receiver = holdInstance(kolibri::getEnv());
    return spec_->functions[index].invoke(rt, receiver.get(), args, count);
  }

  facebook::jsi::Value SharedObjectState::getPropertyHolding(
    facebook::jsi::Runtime& rt,
    const uint32_t index
  ) const {
    const kolibri::Ref<> receiver = holdInstance(kolibri::getEnv());
    return spec_->properties[index].get(rt, receiver.get());
  }

  void SharedObjectState::setPropertyHolding(
    facebook::jsi::Runtime& rt,
    const uint32_t index,
    const facebook::jsi::Value& value
  ) const {
    const kolibri::Ref<> receiver = holdInstance(kolibri::getEnv());
    spec_->properties[index].set(rt, receiver.get(), value);
  }

  kolibri::Ref<> SharedObjectState::holdInstance(JNIEnv* env) const {
    const jobject instance = instance_.newLocal(env);
    if (instance != nullptr && instance_.global() == nullptr) {
      instance_.promote(env, instance);
    }
    return kolibri::Ref<>::adopt(env, instance);
  }

  void SharedObjectState::release() {
    if (released_.exchange(true, std::memory_order_acq_rel)) {
      return;
    }

    if (!instance_) {
      return;
    }

    if (auto* global = instance_.global(); global != nullptr) {
      JExpoTypes::release(kolibri::getEnv(), global);
    } else {
      const objects::ScopedInstance instance(instance_);
      JExpoTypes::release(kolibri::getEnv(), instance.get());
    }

    instance_.reset();
  }
}
