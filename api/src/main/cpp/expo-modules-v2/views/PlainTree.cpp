#include <expo-modules-v2/views/PlainTree.h>

#include <kolibri/box.h>
#include <kolibri/class.h>
#include <kolibri/Ref.h>
#include <kolibri/string_utils.h>

namespace expo::modules::v2::views {
  namespace {
    void fill(JNIEnv* env, jobject value, PlainValue& plain) {
      if (value == nullptr) {
        return;
      }
      if (env->IsInstanceOf(value, kolibri::JDouble::javaClass(env))) {
        plain.kind = tree::TreeKind::NUMBER;
        plain.number = kolibri::UnownedRef<kolibri::JDouble>(value)->doubleValue(env);
      } else if (env->IsInstanceOf(value, kolibri::JBoolean::javaClass(env))) {
        plain.kind = tree::TreeKind::BOOL;
        plain.boolean = kolibri::UnownedRef<kolibri::JBoolean>(value)->booleanValue(env) == JNI_TRUE;
      } else if (env->IsInstanceOf(value, kolibri::JString::javaClass(env))) {
        plain.kind = tree::TreeKind::STRING;
        plain.string = kolibri::toStdString(env, static_cast<jstring>(value));
      } else if (env->IsInstanceOf(value, kolibri::JInteger::javaClass(env))) {
        plain.kind = tree::TreeKind::NUMBER;
        plain.number = kolibri::UnownedRef<kolibri::JInteger>(value)->intValue(env);
      } else if (env->IsInstanceOf(value, kolibri::JLong::javaClass(env))) {
        plain.kind = tree::TreeKind::NUMBER;
        plain.number = static_cast<double>(kolibri::UnownedRef<kolibri::JLong>(value)->longValue(env));
      } else if (env->IsInstanceOf(value, kolibri::JFloat::javaClass(env))) {
        plain.kind = tree::TreeKind::NUMBER;
        plain.number = kolibri::UnownedRef<kolibri::JFloat>(value)->floatValue(env);
      } else if (env->IsInstanceOf(value, kolibri::JList::javaClass(env))) {
        plain.kind = tree::TreeKind::ARRAY;
        const auto list = kolibri::UnownedRef<kolibri::JList>(value);
        const jint size = list->size(env);
        plain.items.resize(static_cast<size_t>(size));
        for (jint i = 0; i < size; i++) {
          const kolibri::Ref<> element = list->get(env, i);
          fill(env, element.get(), plain.items[static_cast<size_t>(i)]);
        }
      } else if (env->IsInstanceOf(value, kolibri::JMap::javaClass(env))) {
        plain.kind = tree::TreeKind::OBJECT;
        const kolibri::Ref<kolibri::JSet> entrySet = kolibri::UnownedRef<kolibri::JMap>(value)->entrySet(env);
        const kolibri::Ref<kolibri::JIterator> iterator = entrySet->iterator(env);
        while (iterator->hasNext(env)) {
          const auto entry = iterator->next(env).staticCast<kolibri::JMapEntry>();
          const kolibri::Ref<> key = entry->getKey(env);
          if (!key || !env->IsInstanceOf(key.get(), kolibri::JString::javaClass(env))) {
            continue;
          }
          const kolibri::Ref<> item = entry->getValue(env);
          auto& [name, child] = plain.entries.emplace_back(
            kolibri::toStdString(env, static_cast<jstring>(key.get())),
            PlainValue{}
          );
          fill(env, item.get(), child);
        }
      }
    }
  } // namespace

  PlainValue plainValueOfJava(JNIEnv* env, jobject value) {
    PlainValue plain;
    fill(env, value, plain);
    return plain;
  }
} // namespace expo::modules::v2::views
