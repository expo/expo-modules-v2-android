#pragma once

#include <memory>
#include <string_view>
#include <vector>

#include <jni.h>

#include <jsi/jsi.h>

#include <expo-modules-v2/Config.h>
#include <expo-modules-v2/records/RecordSchema.h>
#include <expo-modules-v2/utils/StringLruCache.h>

namespace expo::modules::v2 {
  /** The property names of a record's fields, in the order of [schema]'s fields. */
  struct RecordPropNames {
    const RecordSchema* schema;
    std::vector<facebook::jsi::PropNameID> fieldNames;
  };

  /**
   * The `PropNameID`s of one runtime, so a property name that keeps coming back is not made anew:
   * the field names of every record, and recently used short ASCII names, least recently used
   * evicted first. One per thread, cleared when it is asked for with another runtime or its
   * runtime goes away.
   */
  class PropNameIDCache {
  public:
    [[nodiscard]] static PropNameIDCache& get(facebook::jsi::Runtime& rt);

    static void clearForRuntime(const facebook::jsi::Runtime& rt) noexcept;

    /** The field names of the record with [schemaId]. They stay until the cache is cleared. */
    [[nodiscard]] const RecordPropNames& forRecord(
      facebook::jsi::Runtime& rt,
      int32_t schemaId
    );

    /**
     * The name for the ASCII [key], or null when [key] is longer than the cache takes. The pointer
     * is valid until the next call.
     */
    [[nodiscard]] const facebook::jsi::PropNameID* forAscii(
      facebook::jsi::Runtime& rt,
      std::string_view key
    );

    /**
     * [name] as a property name. A short ASCII name - nearly every one - is copied out with one
     * `GetStringRegion` and comes from the cache, instead of turning into a heap `std::string` and
     * then a new JS string the runtime looks up in its identifier table on every access. A copy of
     * the cached name, because whatever runs before it is used - a getter, a setter, decoding the
     * value that goes under it - can evict it. Any other name crosses as UTF-16, so it keeps every
     * character. Null, which a Java map takes as a key, is the empty name.
     */
    [[nodiscard]] facebook::jsi::PropNameID forJString(
      facebook::jsi::Runtime& rt,
      JNIEnv* env,
      jstring name
    );

  private:
    static PropNameIDCache& threadLocal();

    void activate(facebook::jsi::Runtime& rt);

    void clear() noexcept;

    [[nodiscard]] const RecordPropNames& createRecordNames(facebook::jsi::Runtime& rt, int32_t schemaId);

    facebook::jsi::Runtime* runtime_ = nullptr;
    std::vector<std::unique_ptr<RecordPropNames>> recordsBySchema_;
    StringLruCache<facebook::jsi::PropNameID, config::kPropertyNameCacheSlots - 1> asciiNames_;
  };
}
