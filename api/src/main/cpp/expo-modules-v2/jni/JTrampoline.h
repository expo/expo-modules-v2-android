#pragma once

#include <string_view>

#include <jni.h>

#include <kolibri/JavaClass.h>
#include <kolibri/Ref.h>
#include <kolibri/array.h>
#include <kolibri/members/StaticMethod.h>

namespace expo::modules::v2 {
  struct JTrampoline : kolibri::JavaClass<JTrampoline> {
    static constexpr std::string_view descriptor = "io/github/expo/modules/v2/args/Trampoline";

    static constexpr jint kOverflowArgumentsSentinel = -1;

    static kolibri::Ref<> takeOverflowResult(JNIEnv* env);

    static kolibri::Ref<kolibri::JObjectArray> prepareOverflowArguments(JNIEnv* env);

    /**
     * Writes [value] into the calling thread's bridge buffer with the dynamic codec; its length, or
     * -1 when the codec can't carry it. The caller holds the buffer's claim.
     */
    static jint writeDynamic(JNIEnv* env, jobject value);

    /**
     * The value the dynamic codec wrote at [offset] of the calling thread's bridge buffer, [length]
     * bytes long, as Kotlin reads it. The caller holds the buffer's claim.
     */
    static kolibri::Ref<> readDynamic(JNIEnv* env, jint offset, jint length);

  private:
    static constexpr StaticMethod<"takeOverflowResult", kolibri::Ref<>()> takeOverflowResult_{};
    static constexpr StaticMethod<
      "prepareOverflowArguments",
      kolibri::Ref<kolibri::JObjectArray>()
    > prepareOverflowArguments_{};
    static constexpr StaticMethod<"writeDynamic", jint(jobject)> writeDynamic_{};
    static constexpr StaticMethod<"readDynamic", kolibri::Ref<>(jint, jint)> readDynamic_{};
  };
}
