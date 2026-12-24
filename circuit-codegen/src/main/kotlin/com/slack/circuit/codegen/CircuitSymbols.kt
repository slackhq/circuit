// Copyright (C) 2024 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.codegen

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSType
import com.squareup.kotlinpoet.ClassName

/**
 * Runtime [KSType]s the processor matches parameters against.
 *
 * Circuit and SubCircuit runtimes are independent, so a consumer may have only one on its
 * classpath. Each type is loaded lazily and only accessed by its own [CodegenTarget]; accessing an
 * absent type is an [error], since the matching annotation guarantees its runtime is present.
 *
 * Compose UI is optional. Only UI factories match against [modifier], so a module with presenters
 * and no Compose UI, like the shared module of a SwiftUI app, still gets its presenter factories.
 */
internal class CircuitSymbols(resolver: Resolver) {
  /** Compose UI's `Modifier`, or null when Compose UI is not on the classpath. */
  val modifier: KSType? = resolver.loadOptionalKSType(CircuitNames.MODIFIER)

  // Circuit runtime types.
  private val circuitUiStateOrNull = resolver.loadOptionalKSType(CircuitNames.CIRCUIT_UI_STATE)
  private val screenOrNull = resolver.loadOptionalKSType(CircuitNames.SCREEN)
  private val navigatorOrNull = resolver.loadOptionalKSType(CircuitNames.NAVIGATOR)
  private val circuitContextOrNull = resolver.loadOptionalKSType(CircuitNames.CIRCUIT_CONTEXT)

  // SubCircuit runtime types.
  private val subCircuitUiStateOrNull =
    resolver.loadOptionalKSType(CircuitNames.SUB_CIRCUIT_UI_STATE)

  val circuitUiState: KSType
    get() = circuitUiStateOrNull.require(CircuitNames.CIRCUIT_UI_STATE)

  val screen: KSType
    get() = screenOrNull.require(CircuitNames.SCREEN)

  val navigator: KSType
    get() = navigatorOrNull.require(CircuitNames.NAVIGATOR)

  val circuitContext: KSType
    get() = circuitContextOrNull.require(CircuitNames.CIRCUIT_CONTEXT)

  val subCircuitUiState: KSType
    get() = subCircuitUiStateOrNull.require(CircuitNames.SUB_CIRCUIT_UI_STATE)

  private fun KSType?.require(name: ClassName): KSType =
    this ?: error("Could not find ${name.canonicalName} in classpath")

  private fun Resolver.loadOptionalKSType(name: ClassName): KSType? {
    return getClassDeclarationByName(getKSNameFromString(name.canonicalName))?.asType(emptyList())
  }
}
