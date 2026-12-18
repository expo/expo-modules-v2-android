package io.github.expo.modules.v2.compiler.ir

import beverc.Mirror

/*
 * A runtime type several features' templates build (see records/RecordMirrors.kt).
 */

/** `AnyType(descriptor, useBuffer)`: how a value crosses, as a module's builder and a view's props take it. */
@Mirror("io.github.expo.modules.v2.types.AnyType")
interface AnyTypeMirror
