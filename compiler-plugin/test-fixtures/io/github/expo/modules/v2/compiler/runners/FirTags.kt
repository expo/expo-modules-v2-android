package io.github.expo.modules.v2.compiler.runners

import org.jetbrains.kotlin.test.builders.TestConfigurationBuilder
import org.jetbrains.kotlin.test.directives.FirDiagnosticsDirectives

/**
 * Diagnostics tests append a `GENERATED_FIR_TAGS` footer to every test file. It says nothing this
 * plugin's tests check, so it is turned off to keep the test data to what they assert.
 */
internal fun TestConfigurationBuilder.disableGeneratedFirTags() {
  defaultDirectives {
    +FirDiagnosticsDirectives.DISABLE_GENERATED_FIR_TAGS
  }
}
