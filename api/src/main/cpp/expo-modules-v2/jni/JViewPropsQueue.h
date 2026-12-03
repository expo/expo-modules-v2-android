#pragma once

#include <string_view>

#include <jni.h>

#include <kolibri/JavaClass.h>
#include <kolibri/members/StaticMethod.h>

namespace expo::modules::v2 {
  /** PROTOTYPE. `io.github.expo.modules.v2.views.ViewPropsQueue`: Kotlin's end of the props queue. */
  struct JViewPropsQueue : kolibri::JavaClass<JViewPropsQueue> {
    static constexpr std::string_view descriptor = "io/github/expo/modules/v2/views/ViewPropsQueue";

    /** The id that items for [decoder], a `ViewPropsDecoder`, carry. */
    static jint registerDecoder(JNIEnv* env, jobject decoder) { return register_(env, decoder); }

    /**
     * Decodes [items] items and then releases [released] handles, the [length] bytes that the calling
     * thread's bridge buffer holds in the layout `ViewPropsQueue::decode` writes.
     */
    static void decodeBatch(JNIEnv* env, jint items, jint released, jint length) {
      decodeBatch_(env, items, released, length);
    }

    /** Finds the class and [decodeBatch] now, on the calling thread, for the threads that call later. */
    static void resolve(JNIEnv* env) { (void)decodeBatch_.id(env); }

  private:
    static constexpr StaticMethod<"register", jint(jobject)> register_{};
    static constexpr StaticMethod<"decodeBatch", void(jint, jint, jint)> decodeBatch_{};
  };
} // namespace expo::modules::v2
