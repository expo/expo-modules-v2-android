#include <expo-modules-v2/views/ViewPropsBatch.h>

#include <algorithm>
#include <cstring>

#include <kolibri/binary/BinaryBuffer.h>
#include <kolibri/env.h>

#include <expo-modules-v2/utils/Log.h>
#include <expo-modules-v2/views/StagedViewProps.h>

namespace expo::modules::v2::views {
  namespace {
    /** How many handles one JNI call reserves. */
    constexpr jint kReserveCount = 512;

    /** A record's header: decoder id, base handle, target handle, payload length. */
    constexpr size_t kHeaderSize = sizeof(int32_t) + 2 * sizeof(int64_t) + sizeof(int32_t);

    jclass batchClass = nullptr;
    jmethodID registerMethod = nullptr;
    jmethodID reserveMethod = nullptr;
    jmethodID decodeMethod = nullptr;

    template <typename T>
    void put(std::vector<uint8_t>& bytes, T value) {
      const size_t at = bytes.size();
      bytes.resize(at + sizeof(T));
      std::memcpy(bytes.data() + at, &value, sizeof(T));
    }
  } // namespace

  ViewPropsBatch& ViewPropsBatch::current() {
    thread_local ViewPropsBatch batch;
    return batch;
  }

  void ViewPropsBatch::registerNatives(JNIEnv* env) {
    jclass local = env->FindClass("io/github/expo/modules/v2/views/ViewPropsBatch");
    batchClass = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    registerMethod = env->GetStaticMethodID(batchClass, "register", "(Ljava/lang/Object;)I");
    reserveMethod = env->GetStaticMethodID(batchClass, "reserve", "(I)[J");
    decodeMethod = env->GetStaticMethodID(batchClass, "decode", "(III)V");
  }

  int32_t ViewPropsBatch::registerDecoder(JNIEnv* env, jobject decoder) {
    const jint id = env->CallStaticIntMethod(batchClass, registerMethod, decoder);
    if (env->ExceptionCheck()) {
      env->ExceptionClear();
      return -1;
    }
    return id;
  }

  int64_t ViewPropsBatch::takeHandle(JNIEnv* env) {
    if (handles_.empty()) {
      const auto array = static_cast<jlongArray>(env->CallStaticObjectMethod(batchClass, reserveMethod, kReserveCount));
      if (env->ExceptionCheck() || array == nullptr) {
        env->ExceptionClear();
        return 0;
      }
      handles_.resize(kReserveCount);
      env->GetLongArrayRegion(array, 0, kReserveCount, reinterpret_cast<jlong*>(handles_.data()));
      env->DeleteLocalRef(array);
      // Handed out in the order they were reserved.
      std::reverse(handles_.begin(), handles_.end());
    }
    const int64_t handle = handles_.back();
    handles_.pop_back();
    return handle;
  }

  void ViewPropsBatch::append(
    const int32_t decoderId,
    const int64_t baseHandle,
    const int64_t target,
    const uint8_t* payload,
    const size_t length
  ) {
    put<int32_t>(bytes_, decoderId);
    put<int64_t>(bytes_, baseHandle);
    put<int64_t>(bytes_, target);
    put<int32_t>(bytes_, static_cast<int32_t>(length));
    bytes_.insert(bytes_.end(), payload, payload + length);
    records_++;
  }

  void ViewPropsBatch::flush(JNIEnv* env) {
    size_t offset = 0;
    while (offset < bytes_.size() || records_ != 0) {
      const kolibri::binary::BinaryBuffer::Claim claim;
      if (!claim) {
        // Nothing else holds the buffer at the points that flush; keep the records for the next flush.
        logLine("Batched view props were not decoded: the bridge buffer is in use");
        return;
      }
      kolibri::binary::BinaryBuffer& out = claim.buffer();
      out.clear();
      jint count = 0;
      while (offset < bytes_.size()) {
        int32_t length = 0;
        std::memcpy(&length, bytes_.data() + offset + kHeaderSize - sizeof(int32_t), sizeof(int32_t));
        const size_t recordSize = kHeaderSize + static_cast<size_t>(length);
        if (out.size() + recordSize > kolibri::binary::kBufferCapacity) {
          break;
        }
        out.writeBytes(bytes_.data() + offset, recordSize);
        offset += recordSize;
        count++;
      }
      records_ -= static_cast<size_t>(count);
      const size_t recordsEnd = out.size();
      // After the records: a record may build on props that a release frees.
      const size_t released = records_ == 0
                                ? StagedViewProps::drainReleased(out, (kolibri::binary::kBufferCapacity - recordsEnd) / 8)
                                : 0;
      env->CallStaticVoidMethod(
        batchClass,
        decodeMethod,
        count,
        static_cast<jint>(recordsEnd),
        static_cast<jint>(released)
      );
      if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
      }
      if (count == 0 && records_ != 0) {
        // A record larger than the buffer: drop it rather than loop.
        logLine("A batched view props record does not fit the bridge buffer; dropped");
        bytes_.clear();
        records_ = 0;
        break;
      }
    }
    bytes_.clear();
    records_ = 0;
  }

  void flushPendingViewProps() {
    ViewPropsBatch& batch = ViewPropsBatch::current();
    if (!batch.empty()) {
      batch.flush(kolibri::getEnv());
    }
  }
} // namespace expo::modules::v2::views
