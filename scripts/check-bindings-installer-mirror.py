#!/usr/bin/env python3
"""Checks react/src/main/cpp/expo-modules-v2-react/ExpoBindingsInstaller.h against React Native.

React Native's prefab does not ship `react/runtime/BindingsInstaller.h` or
`react/runtime/jni/JBindingsInstaller.h`, so ExpoBindingsInstaller.h declares copies of them, and
React Native's compiled code calls into those copies. Nothing in the build compares the two. This
script does, in two steps:

1. Source: fetches both headers at the React Native release's tag and compiles them, on the host,
   next to the mirror (scripts/check-bindings-installer-mirror.cpp). The compiler compares the types;
   the program compares where the `BindingsInstaller` part sits and which vtable slot
   `getBindingsInstallFunc` takes.
2. Binary: disassembles the arm64-v8a `libreactnative.so` of that release's `react-android` AAR and
   finds where `JReactInstance` calls the installer, to check it uses that offset and slot.

Usage: scripts/check-bindings-installer-mirror.py [--rn-version 0.88.1] [--aar path/to/release.aar]

The React Native version defaults to the one gradle/libs.versions.toml pins. The AAR and fbjni's
headers come from the Gradle cache when it has them, otherwise from Maven Central. Needs a host C++20
compiler (`$CXX`, default `c++`), a JDK (`$JAVA_HOME`, for jni.h) and an NDK (for llvm-objdump and
llvm-readelf; found under `$ANDROID_HOME`, `$ANDROID_SDK_ROOT` or ~/Android/Sdk).
"""

from __future__ import annotations

import argparse
import glob
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CHECK_SOURCE = ROOT / "scripts" / "check-bindings-installer-mirror.cpp"
MIRROR_INCLUDE_DIR = ROOT / "react" / "src" / "main" / "cpp"

RN_RAW = "https://raw.githubusercontent.com/facebook/react-native/v{version}/packages/react-native/{path}"
RN_HEADERS = {
    "react/runtime/BindingsInstaller.h": "ReactCommon/react/runtime/BindingsInstaller.h",
    "react/runtime/jni/JBindingsInstaller.h": "ReactAndroid/src/main/jni/react/runtime/jni/JBindingsInstaller.h",
}
REACT_INSTANCE_H = "ReactCommon/react/runtime/ReactInstance.h"

MAVEN = os.environ.get("MAVEN_CENTRAL_REPOSITORY_URL", "https://repo1.maven.org/maven2")
GRADLE_FILES = Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1"

# The function-local static fbjni's inline `cthis()` keeps the field ID in. React Native exports it,
# so its GOT slot finds the one place that turns a Java BindingsInstaller into the C++ object.
HYBRID_DATA_FIELD = (
    "facebook::jni::HybridClass<facebook::react::JBindingsInstaller, "
    "facebook::jni::detail::BaseHybridClass>::JavaPart::cthis() const::hybridDataField"
)


def fail(message: str) -> None:
    print(f"FAIL {message}", file=sys.stderr)
    sys.exit(1)


def fetch(url: str, destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    # Maven Central redirects React Native's artifacts to repo.reactnative.dev, which answers
    # urllib's default User-Agent with 403.
    request = urllib.request.Request(url, headers={"User-Agent": "check-bindings-installer-mirror"})
    try:
        with urllib.request.urlopen(request) as response, open(destination, "wb") as out:
            shutil.copyfileobj(response, out)
    except urllib.error.HTTPError as error:
        fail(f"{url}: HTTP {error.code}")


def pinned_rn_version() -> str:
    toml = (ROOT / "gradle" / "libs.versions.toml").read_text()
    match = re.search(r'^react-native\s*=\s*"([^"]+)"', toml, re.MULTILINE)
    if not match:
        fail("no react-native version in gradle/libs.versions.toml")
    return match.group(1)


def maven_artifact(group: str, name: str, version: str, file_name: str, work: Path) -> Path:
    cached = sorted(GRADLE_FILES.glob(f"{group}/{name}/{version}/*/{file_name}"))
    if cached:
        return cached[0]
    destination = work / "maven" / file_name
    url = f"{MAVEN}/{group.replace('.', '/')}/{name}/{version}/{file_name}"
    print(f"Downloading {url}")
    fetch(url, destination)
    return destination


def fbjni_version(rn_version: str, work: Path) -> str:
    pom = maven_artifact(
        "com.facebook.react", "react-android", rn_version, f"react-android-{rn_version}.pom", work
    ).read_text()
    match = re.search(
        r"<groupId>com\.facebook\.fbjni</groupId>\s*<artifactId>fbjni</artifactId>\s*<version>([^<]+)</version>",
        pom,
    )
    if not match:
        fail(f"react-android {rn_version}'s POM names no fbjni version")
    return match.group(1)


def extract(aar: Path, prefix: str, destination: Path) -> None:
    """Extracts the entries of `aar` under `prefix` into `destination`, minus the prefix."""
    with zipfile.ZipFile(aar) as archive:
        for entry in archive.namelist():
            if not entry.startswith(prefix) or entry.endswith("/"):
                continue
            relative = Path(entry[len(prefix):])
            if relative.is_absolute() or ".." in relative.parts:
                fail(f"{aar} holds an entry outside its own tree: {entry}")
            target = destination / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(entry) as source, open(target, "wb") as out:
                shutil.copyfileobj(source, out)


def ndk_tool(name: str) -> str:
    sdk_roots = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"), str(Path.home() / "Android" / "Sdk")]
    for sdk in filter(None, sdk_roots):
        found = sorted(glob.glob(f"{sdk}/ndk/*/toolchains/llvm/prebuilt/*/bin/{name}"))
        if found:
            return found[-1]
    on_path = shutil.which(name)
    if on_path:
        return on_path
    fail(f"no {name}: install an NDK or put {name} on PATH")
    raise AssertionError


def check_source(rn_version: str, rn_aar: Path, work: Path) -> tuple[int, int]:
    """Step 1. Returns the (offset, slot) React Native's own headers give."""
    headers = work / "rn-headers"
    for include_path, rn_path in RN_HEADERS.items():
        fetch(RN_RAW.format(version=rn_version, path=rn_path), headers / include_path)

    # ReactInstance.h, which both headers include for one type alias, includes most of ReactCommon,
    # which prefab does not ship either. Stand in for it with that alias, copied from the real one.
    react_instance = work / "ReactInstance.h"
    fetch(RN_RAW.format(version=rn_version, path=REACT_INSTANCE_H), react_instance)
    aliases = re.findall(r"^\s*using BindingsInstallFunc\s*=[^;]*;", react_instance.read_text(), re.MULTILINE)
    if len(aliases) != 1:
        fail(f"ReactInstance.h at v{rn_version} does not declare BindingsInstallFunc in one statement")
    (headers / "react/runtime/ReactInstance.h").write_text(
        "#pragma once\n#include <functional>\n#include <jsi/jsi.h>\n"
        "namespace facebook::react {\nclass ReactInstance {\n public:\n"
        f"{aliases[0].strip()}\n}};\n}} // namespace facebook::react\n"
    )

    prefab = work / "prefab"
    extract(rn_aar, "prefab/modules/jsi/include/", prefab / "jsi")
    extract(rn_aar, "prefab/modules/reactnative/include/", prefab / "reactnative")
    fbjni = fbjni_version(rn_version, work)
    fbjni_aar = maven_artifact("com.facebook.fbjni", "fbjni", fbjni, f"fbjni-{fbjni}.aar", work)
    extract(fbjni_aar, "prefab/modules/fbjni/include/", prefab / "fbjni")

    java_home = os.environ.get("JAVA_HOME")
    if not java_home or not (Path(java_home) / "include" / "jni.h").exists():
        fail("JAVA_HOME does not point at a JDK with include/jni.h")
    jni_platform = "darwin" if sys.platform == "darwin" else "linux"

    binary = work / "check"
    compile_command = [
        os.environ.get("CXX", "c++"), "-std=c++20", "-Wall", "-Wextra",
        # fbjni's headers drag in inline functions that call into libfbjni, which is not linked.
        # The check calls none of them, so they are dropped before linking.
        "-ffunction-sections", "-Wl,--gc-sections" if sys.platform != "darwin" else "-Wl,-dead_strip",
        f"-I{headers}", f"-I{MIRROR_INCLUDE_DIR}",
        f"-I{prefab / 'jsi'}", f"-I{prefab / 'reactnative'}", f"-I{prefab / 'fbjni'}",
        f"-I{java_home}/include", f"-I{java_home}/include/{jni_platform}",
        str(CHECK_SOURCE), "-o", str(binary),
    ]
    if subprocess.run(compile_command).returncode != 0:
        fail("the mirror does not match React Native's declarations (see the compiler errors above)")
    result = subprocess.run([str(binary)], capture_output=True, text=True)
    print(result.stdout, end="")
    print(result.stderr, end="", file=sys.stderr)
    if result.returncode != 0:
        fail("the mirror's layout differs from React Native's")
    match = re.search(r"^layout offset=(\d+) slot=(\d+)$", result.stdout, re.MULTILINE)
    if not match:
        fail("the layout check printed no layout")
    return int(match.group(1)), int(match.group(2))


INSTRUCTION = re.compile(r"^\s*([0-9a-f]+):\s+(\S+)\s*(.*)$")


def instructions(disassembly: str) -> list[tuple[int, str, str]]:
    parsed = []
    for line in disassembly.splitlines():
        match = INSTRUCTION.match(line)
        if match:
            parsed.append((int(match.group(1), 16), match.group(2), match.group(3)))
    return parsed


def check_binary(rn_aar: Path, offset: int, slot: int, work: Path) -> None:
    """Step 2. Checks libreactnative.so calls `getBindingsInstallFunc` at (offset, slot)."""
    extract(rn_aar, "jni/arm64-v8a/", work / "so")
    library = work / "so" / "libreactnative.so"

    relocations = subprocess.run(
        [ndk_tool("llvm-readelf"), "--relocations", "--wide", "--demangle", str(library)],
        capture_output=True, text=True, check=True,
    ).stdout
    got_slots = [
        int(line.split()[0], 16)
        for line in relocations.splitlines()
        # `<offset> <info> R_AARCH64_GLOB_DAT <value> <symbol> + <addend>`
        if f" {HYBRID_DATA_FIELD} + " in line and "guard variable" not in line
    ]
    if len(got_slots) != 1:
        fail(f"expected one GOT slot for {HYBRID_DATA_FIELD} in libreactnative.so, found {len(got_slots)}")
    got = got_slots[0]
    page, page_offset = got & ~0xFFF, got & 0xFFF

    code = instructions(subprocess.run(
        [ndk_tool("llvm-objdump"), "--disassemble", "--no-show-raw-insn", "--section=.text", str(library)],
        capture_output=True, text=True, check=True,
    ).stdout)

    calls = []
    for index, (_, mnemonic, operands) in enumerate(code):
        # adrp xN, <page>; ...; ldr xM, [xN, #<page offset>]: the address of the field ID.
        if mnemonic != "ldr" or not re.fullmatch(rf"(x\d+), \[(x\d+), #0x{page_offset:x}\]", operands):
            continue
        register = operands.split("[")[1].split(",")[0]
        if not any(
            m == "adrp" and re.match(rf"{register}, 0x{page:x}\b", o) for _, m, o in code[max(0, index - 4):index]
        ):
            continue
        # Then getHybridDataFromField(object, field) returns the BaseHybridClass*, in x0.
        window = code[index + 1:index + 6]
        get = next((i for i, (_, m, o) in enumerate(window) if m == "bl" and "getHybridDataFromField" in o), None)
        if get is None:
            continue
        calls.append(index + 1 + get)

    if not calls:
        fail("found no call to getHybridDataFromField with JBindingsInstaller's field in libreactnative.so")

    for call in calls:
        window = code[call + 1:call + 9]
        listing = "\n".join(f"  {address:x}: {m} {o}" for address, m, o in code[call - 3:call + 9])
        # this += offset, then load its vptr: `ldr xV, [x0, #off]!`, `ldr xV, [x0, #off]` or `ldr xV, [x0]`.
        vptr = next(
            ((i, re.fullmatch(r"(x\d+), \[x0(?:, #0x([0-9a-f]+))?\]!?", o)) for i, (_, m, o) in enumerate(window)
             if m == "ldr" and re.fullmatch(r"(x\d+), \[x0(?:, #0x([0-9a-f]+))?\]!?", o)),
            None,
        )
        if vptr is None:
            fail(f"no vptr load after getHybridDataFromField; review by hand:\n{listing}")
        vptr_index, vptr_match = vptr
        found_offset = int(vptr_match.group(2) or "0", 16)
        # Then the vtable entry, `ldr xF, [xV, #slot * 8]`, and the call, `blr xF`.
        entry = next(
            ((i, re.fullmatch(rf"(x\d+), \[{vptr_match.group(1)}(?:, #0x([0-9a-f]+))?\]", o))
             for i, (_, m, o) in enumerate(window[vptr_index + 1:], vptr_index + 1)
             if m == "ldr" and re.fullmatch(rf"(x\d+), \[{vptr_match.group(1)}(?:, #0x([0-9a-f]+))?\]", o)),
            None,
        )
        if entry is None:
            fail(f"no vtable load after the vptr load; review by hand:\n{listing}")
        entry_index, entry_match = entry
        if not any(m == "blr" and o == entry_match.group(1) for _, m, o in window[entry_index + 1:entry_index + 4]):
            fail(f"no call through the vtable entry; review by hand:\n{listing}")
        found_slot = int(entry_match.group(2) or "0", 16) // 8

        print(f"libreactnative.so calls getBindingsInstallFunc at offset {found_offset}, slot {found_slot}:\n{listing}")
        if (found_offset, found_slot) != (offset, slot):
            fail(f"libreactnative.so uses offset {found_offset}, slot {found_slot}; the headers say {offset}, {slot}")
        print(f"ok   libreactnative.so matches: offset {offset}, slot {slot}")


def main() -> None:
    sys.stdout.reconfigure(line_buffering=True)
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--rn-version", help="React Native release to check against (default: the pinned one)")
    parser.add_argument("--aar", type=Path, help="react-android release AAR (default: Gradle cache or Maven Central)")
    args = parser.parse_args()

    rn_version = args.rn_version or pinned_rn_version()
    print(f"Checking the BindingsInstaller mirror against React Native {rn_version}")
    with tempfile.TemporaryDirectory() as directory:
        work = Path(directory)
        rn_aar = args.aar or maven_artifact(
            "com.facebook.react", "react-android", rn_version, f"react-android-{rn_version}-release.aar", work
        )
        offset, slot = check_source(rn_version, rn_aar, work)
        check_binary(rn_aar, offset, slot, work)
    print(f"The mirror matches React Native {rn_version}.")


if __name__ == "__main__":
    main()
