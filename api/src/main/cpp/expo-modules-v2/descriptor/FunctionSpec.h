#pragma once

#include <jni.h>

#include <string>
#include <string_view>
#include <vector>

#include <expo-modules-v2/descriptor/ExpectedType.h>

namespace expo::modules::v2::descriptor {
  // MUST stay in sync with Kotlin `ModuleFunctionDefinition.FLAG_ASYNC`
  inline constexpr int kFunctionFlagAsync = 1;

  struct FunctionSpec {
    /** The trailing parameter of an async trampoline. */
    static constexpr std::string_view kPromiseHandleDescriptor =
      "Lio/github/expo/modules/v2/async/PromiseHandle;";

    std::string name;
    std::string methodName;
    std::vector<ExpectedType> argTypes;
    ExpectedType returnType;

    bool async = false;

    jclass declaringClass = nullptr;

    /** The method id, filled by the derived spec's `resolve` on first use. A cache, not an input. */
    mutable jmethodID method = nullptr;

    [[nodiscard]] bool hasBufferedArgs() const;

    [[nodiscard]] bool needsLocalFrame() const;

    /**
     * Whether every argument that takes a JNI local reference is a shared object, which takes one at
     * most.
     */
    [[nodiscard]] bool onlySharedObjectsNeedLocals() const;

    /**
     * Whether converting the arguments can run JavaScript: reading a record, a list or an untyped
     * value calls the getters on it. Those can do anything, releasing a shared object included.
     */
    [[nodiscard]] bool argumentsMayRunJS() const;

  protected:
    [[nodiscard]] std::string functionSignature() const;
  };
}
