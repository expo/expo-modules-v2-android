// Compiled and run on the host by scripts/check-bindings-installer-mirror.py, against React Native's
// own BindingsInstaller.h and JBindingsInstaller.h at the version being checked, next to the mirror
// of BindingsInstaller and the class that stands in for JBindingsInstaller in react/src/main/cpp/expo-modules-v2-react/ExpoBindingsInstaller.h. Fails to compile, or
// exits non-zero, when the mirror's layout differs from React Native's. On success it prints the
// layout React Native's compiled call site has to use, which the script then looks for in
// libreactnative.so.
//
// Layout is the same on every LP64 target of the Itanium C++ ABI, so the host's answer holds for
// arm64-v8a.

#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string_view>
#include <type_traits>
#include <utility>

#include <react/runtime/jni/JBindingsInstaller.h>

// The mirror declares a class with React Native's name in React Native's namespace. Renamed here so
// both definitions fit in one translation unit. Its includes were all included above, so only the
// mirror's own text is renamed.
#define BindingsInstaller MirrorBindingsInstaller
#include <expo-modules-v2-react/ExpoBindingsInstaller.h>
#undef BindingsInstaller

namespace {
  using BaseHybridClass = facebook::jni::detail::BaseHybridClass;
  using RealBindingsInstaller = facebook::react::BindingsInstaller;
  using RealJBindingsInstaller = facebook::react::JBindingsInstaller;
  using MirrorBindingsInstaller = facebook::react::MirrorBindingsInstaller;
  using ExpoBindingsInstaller = expo::modules::v2::react::ExpoBindingsInstaller;

  template <typename T>
  using InstallFuncOf = decltype(std::declval<T&>().getBindingsInstallFunc());

  static_assert(
    std::is_same_v<InstallFuncOf<RealBindingsInstaller>, InstallFuncOf<MirrorBindingsInstaller>>,
    "getBindingsInstallFunc returns a different type than React Native's");
  static_assert(sizeof(RealBindingsInstaller) == sizeof(MirrorBindingsInstaller));
  static_assert(alignof(RealBindingsInstaller) == alignof(MirrorBindingsInstaller));
  static_assert(std::is_polymorphic_v<MirrorBindingsInstaller>);
  // React Native reaches the installer as a JBindingsInstaller: fbjni's BaseHybridClass, then
  // BindingsInstaller. ExpoBindingsInstaller has both bases itself instead of deriving from it.
  static_assert(std::is_base_of_v<BaseHybridClass, RealJBindingsInstaller>);
  static_assert(std::is_base_of_v<RealBindingsInstaller, RealJBindingsInstaller>);
  static_assert(std::is_base_of_v<BaseHybridClass, ExpoBindingsInstaller>);
  static_assert(std::is_base_of_v<MirrorBindingsInstaller, ExpoBindingsInstaller>);

  /**
   * How far `To` lies from `From` inside a `Complete`: what `static_cast` adds when React Native turns
   * the `BaseHybridClass*` fbjni stores into the `BindingsInstaller*` it calls through. No object is
   * constructed - only the cast's adjustment is measured.
   */
  template <typename Complete, typename To, typename From>
  std::ptrdiff_t subobjectOffset() {
    alignas(Complete) static unsigned char storage[sizeof(Complete)];
    auto* object = reinterpret_cast<Complete*>(storage);
    return reinterpret_cast<unsigned char*>(static_cast<To*>(object)) -
      reinterpret_cast<unsigned char*>(static_cast<From*>(object));
  }

  /** The vtable slot a pointer to a virtual member function calls through, or -1 if not virtual. */
  template <typename Class, typename Function>
  std::ptrdiff_t vtableSlot(Function Class::* member) {
    struct {
      std::uintptr_t ptr;
      std::ptrdiff_t adj;
    } representation;
    static_assert(sizeof(member) == sizeof(representation));
    std::memcpy(&representation, &member, sizeof(member));
#if defined(__arm__) || defined(__aarch64__)
    // The ARM variant: the virtual flag is the low bit of `adj`, `ptr` the slot's byte offset.
    if ((representation.adj & 1) == 0) return -1;
    return static_cast<std::ptrdiff_t>(representation.ptr / sizeof(void*));
#else
    // Generic Itanium: `ptr` is 1 + the slot's byte offset.
    if ((representation.ptr & 1) == 0) return -1;
    return static_cast<std::ptrdiff_t>((representation.ptr - 1) / sizeof(void*));
#endif
  }

  bool check(const char* what, std::ptrdiff_t real, std::ptrdiff_t mirror) {
    const bool same = real == mirror;
    std::fprintf(
      same ? stdout : stderr, "%s %s: React Native %td, mirror %td\n", same ? "ok  " : "FAIL", what, real, mirror);
    return same;
  }
} // namespace

int main() {
  const auto realOffset = subobjectOffset<RealJBindingsInstaller, RealBindingsInstaller, BaseHybridClass>();
  const auto realSlot = vtableSlot(&RealBindingsInstaller::getBindingsInstallFunc);

  bool ok = true;
  ok &= check(
    "BindingsInstaller offset from BaseHybridClass (JBindingsInstaller vs ExpoBindingsInstaller)",
    realOffset,
    subobjectOffset<ExpoBindingsInstaller, MirrorBindingsInstaller, BaseHybridClass>());
  ok &= check(
    "getBindingsInstallFunc vtable slot", realSlot, vtableSlot(&MirrorBindingsInstaller::getBindingsInstallFunc));
  ok &= realSlot >= 0;

  // Read by the script, which then checks libreactnative.so calls through the same place.
  std::printf("layout offset=%td slot=%td\n", realOffset, realSlot);
  return ok ? 0 : 1;
}
