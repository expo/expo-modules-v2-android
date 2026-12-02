#include <expo-modules-v2/views/ViewPropsNatives.h>

#include <algorithm>
#include <array>

#include <kolibri/Ref.h>
#include <kolibri/binary/BinaryBuffer.h>

#include <expo-modules-v2/Config.h>
#include <expo-modules-v2/jni/JViewPropsDecoder.h>
#include <expo-modules-v2/jsi/JavaScriptValue.h>
#include <expo-modules-v2/utils/Throw.h>
#include <expo-modules-v2/views/EncodedViewProps.h>
#include <expo-modules-v2/views/ViewPropsCodec.h>

namespace expo::modules::v2::views {
  namespace {
    /**
     * Writes the props of [handle] that changed since [mountedRevisions] into the calling thread's
     * bridge buffer. Returns the payload's length, or -1 when the handle no longer resolves.
     */
    jint readChanges(JNIEnv* env, jlong handle, jlongArray mountedRevisions) {
      // A view has at most `config::kMaxViewProps` props, so its revisions fit on the stack.
      std::array<int64_t, config::kMaxViewProps> mounted{};
      size_t mountedCount = 0;
      if (mountedRevisions != nullptr) {
        mountedCount = std::min(static_cast<size_t>(env->GetArrayLength(mountedRevisions)), mounted.size());
        env->GetLongArrayRegion(
          mountedRevisions,
          0,
          static_cast<jsize>(mountedCount),
          reinterpret_cast<jlong*>(mounted.data())
        );
      }

      const kolibri::binary::BinaryBuffer::Claim claim;
      if (!claim) {
        throwRuntimeError({"The binary bridge buffer is already in use"});
      }
      kolibri::binary::BinaryBuffer& out = claim.buffer();
      out.clear();
      const int64_t written = EncodedViewProps::writeChangesOf(
        handle,
        out,
        mountedCount == 0 ? nullptr : mounted.data(),
        mountedCount
      );
      if (written < 0) {
        return -1;
      }
      return static_cast<jint>(out.size());
    }
  } // namespace

  void ViewPropsNatives::registerNatives(JNIEnv* env) {
    JavaClass::registerNatives(env)
      .method(
        "nativeCreateCodec",
        [](JNIEnv* env, jobject decoder) -> jlong {
          return reinterpret_cast<jlong>(
            new ViewPropsCodec(kolibri::UnownedRef<JViewPropsDecoder>(decoder)->encodeSpec(env))
          );
        }
      )
      .method(
        "nativeDestroyCodec",
        [](jlong pointer) {
          delete reinterpret_cast<ViewPropsCodec*>(pointer);
        }
      )
      .method(
        "nativeReadChanges",
        [](JNIEnv* env, jlong handle, jlongArray mountedRevisions) -> jint {
          return readChanges(env, handle, mountedRevisions);
        }
      )
      // Test-only: an "owner" stands in for the Fabric props that own an `EncodedViewProps`.
      .method(
        "nativeEncodeForTesting",
        [](jlong codecPointer, jlong valuePointer, jlong previousOwner) -> jlong {
          const auto* codec = reinterpret_cast<const ViewPropsCodec*>(codecPointer);
          const auto* value = reinterpret_cast<const jsi::JavaScriptValue*>(valuePointer);
          const auto* previous = reinterpret_cast<const EncodedViewProps::Shared*>(previousOwner);
          facebook::jsi::Runtime& rt = value->runtime();
          if (!value->value().isObject()) {
            return 0;
          }
          EncodedViewProps::Shared encoded = codec->encodeObject(
            rt,
            value->value().getObject(rt),
            previous != nullptr ? *previous : nullptr
          );
          if (!encoded) {
            return 0;
          }
          return reinterpret_cast<jlong>(new EncodedViewProps::Shared(std::move(encoded)));
        }
      )
      .method(
        "nativeHandleOf",
        [](jlong owner) -> jlong {
          return (*reinterpret_cast<const EncodedViewProps::Shared*>(owner))->handle();
        }
      )
      .method(
        "nativeReleaseOwner",
        [](jlong owner) {
          delete reinterpret_cast<const EncodedViewProps::Shared*>(owner);
        }
      )
      .commit();
  }
} // namespace expo::modules::v2::views
