#include <expo-modules-v2/jni/JTrampoline.h>

namespace expo::modules::v2 {
  kolibri::Ref<> JTrampoline::takeOverflowResult(JNIEnv* env) {
    return takeOverflowResult_(env);
  }

  kolibri::Ref<kolibri::JObjectArray> JTrampoline::prepareOverflowArguments(JNIEnv* env) {
    return prepareOverflowArguments_(env);
  }

  jint JTrampoline::writeDynamic(JNIEnv* env, jobject value) {
    return writeDynamic_(env, value);
  }

  kolibri::Ref<> JTrampoline::readDynamic(JNIEnv* env, const jint offset, const jint length) {
    return readDynamic_(env, offset, length);
  }
}
