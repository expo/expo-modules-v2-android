package io.github.expo.modules.v2.compiler.viewprops

import beverc.Mirror

/*
 * The runtime's view props types, as the shapes and templates of the decoder see them (see
 * records/RecordMirrors.kt).
 */

/**
 * An abstract class rather than an interface, unlike the other mirrors: the decoder's shape overrides
 * its `protected` member, which an interface cannot declare.
 */
@Mirror("io.github.expo.modules.v2.views.GeneratedViewPropsDecoder")
abstract class GeneratedViewPropsDecoderMirror<P> {
  abstract fun defaults(): P

  abstract fun changedMask(old: P, new: P, out: PropsMaskMirror)

  protected abstract fun applyTouched(base: P, input: ViewPropsInputMirror): P
}

@Mirror("io.github.expo.modules.v2.views.ViewPropsDecoder")
interface ViewPropsDecoderMirror<P>

@Mirror("io.github.expo.modules.v2.views.ViewPropsInput")
interface ViewPropsInputMirror {
  fun nextTouched(from: Int): Int
}

@Mirror("io.github.expo.modules.v2.views.PropsMask")
interface PropsMaskMirror {
  fun set(index: Int)
}

@Mirror("io.github.expo.modules.v2.views.ViewPropSpec")
interface ViewPropSpecMirror
