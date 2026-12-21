// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.screen.Screen

/**
 * Decides what a [RouteTracer] records for a screen. The tracer keeps the label only, so a field of
 * a screen leaves the app only if the policy copies it into the label.
 *
 * The tracer calls the policy before it publishes anything. A policy that throws produces
 * [ScreenLabel.Hidden].
 */
@ExperimentalCircuitApi
public fun interface RouteScreenPolicy {
  /** Returns the label to record for [screen]. Return [ScreenLabel.Hidden] to hide the screen. */
  public fun label(screen: Screen): ScreenLabel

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
