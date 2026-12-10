#include "NativeMapAccess.h"

#include <react/jni/ReadableNativeMap.h>

#include "PrivateField.h"

namespace {
  using facebook::react::NativeMap;

  using expo::modules::v2::react::views::detail::FieldTag;
  using expo::modules::v2::react::views::detail::field;

  struct NativeMapContents : FieldTag<NativeMapContents, folly::dynamic NativeMap::*> {};
} // namespace

// Explicit instantiations may name private and protected members; they must be in the template's namespace.
namespace expo::modules::v2::react::views::detail {
  template struct PrivateField<NativeMapContents, &NativeMap::map_>;
} // namespace expo::modules::v2::react::views::detail

namespace expo::modules::v2::react::views {
  const folly::dynamic* nativeMapContents(jobject map) {
    using facebook::react::ReadableNativeMap;
    const auto ref = facebook::jni::wrap_alias(static_cast<ReadableNativeMap::javaobject>(map));
    const NativeMap* native = ref->cthis();
    if (native == nullptr || native->isConsumed) {
      return nullptr;
    }
    return &field<NativeMapContents>(*native);
  }
} // namespace expo::modules::v2::react::views
