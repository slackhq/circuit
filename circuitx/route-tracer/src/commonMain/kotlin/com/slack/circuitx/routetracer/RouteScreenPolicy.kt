// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.screen.Screen

/**
 * Decides what a [RouteTracer] records for a screen and for other content. The tracer keeps the
 * label only, so a field leaves the app only if the policy copies it into the label.
 *
 * The tracer calls the policy before it publishes anything. A policy that throws produces
 * [ScreenLabel.Hidden].
 */
@ExperimentalCircuitApi
public fun interface RouteScreenPolicy {
  /** Returns the label to record for [screen]. Return [ScreenLabel.Hidden] to hide the screen. */
  public fun label(screen: Screen): ScreenLabel

  /**
   * Returns the label to record for [content] that has no [Screen], such as an overlay, the screen
   * of a SubCircuit, or a traced presenter. A string is the name that the app gave to a presenter.
   * The default records that name, or the simple class name, and reads no field.
   */
  public fun contentLabel(content: Any): ScreenLabel =
    ScreenLabel(content as? String ?: content::class.simpleName ?: "Content")

  @ExperimentalCircuitApi
  public companion object {
    /**
     * Records the simple class name of each screen and reads no field.
     *
     * A minified build renames classes, so keep the names of screen classes or use a policy with
     * fixed names. Nested classes with the same simple name get the same label.
     */
    public val ClassNames: RouteScreenPolicy = RouteScreenPolicy { screen ->
      ScreenLabel(screen::class.simpleName ?: "Screen")
    }
  }
}
