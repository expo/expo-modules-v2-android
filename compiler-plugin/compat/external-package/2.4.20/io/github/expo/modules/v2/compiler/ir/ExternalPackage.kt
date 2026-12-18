package io.github.expo.modules.v2.compiler.ir

import org.jetbrains.kotlin.ir.declarations.IrExternalPackageFragment
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.createEmptyExternalPackageFragment
import org.jetbrains.kotlin.name.FqName

/**
 * An empty package outside this module, to parent synthetic declarations. Kotlin 2.4.20+: built from the
 * module itself.
 */
internal fun IrModuleFragment.emptyExternalPackage(fqName: FqName): IrExternalPackageFragment =
  createEmptyExternalPackageFragment(this, fqName)
