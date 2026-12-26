// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing.overlays

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.InstrumentedContent
import com.slack.circuit.foundation.LocalCircuit
import com.slack.circuit.foundation.instrumentedShow
import com.slack.circuit.overlay.AnimatedOverlay
import com.slack.circuit.overlay.Overlay
import com.slack.circuit.overlay.OverlayHost
import com.slack.circuit.overlay.OverlayHostData
import com.slack.circuit.overlay.OverlayNavigator
import com.slack.circuit.overlay.OverlayTransitionController
import com.slack.circuit.overlay.ReadOnlyOverlayApi
import com.slack.circuit.overlay.rememberOverlayHost
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi

/**
 * Remembers an [OverlayHost] that reports each overlay to the tracers of the local `Circuit`, such
 * as `circuitx-tracing` and `circuitx-route-tracer`. A route tree shows the screens in the overlay
 * as its children.
 *
 * Pass it to `ContentWithOverlays`, inside `CircuitCompositionLocals`:
 * ```kotlin
 * CircuitCompositionLocals(circuit) {
 *   ContentWithOverlays(overlayHost = rememberTracingOverlayHost()) {
 *     NavigableCircuitContent(navigator, navStack)
 *   }
 * }
 * ```
 *
 * @param overlayHost the host that shows the overlays.
 */
@ExperimentalCircuitApi
@Composable
public fun rememberTracingOverlayHost(
  overlayHost: OverlayHost = rememberOverlayHost()
): OverlayHost {
  val circuit = LocalCircuit.current
  return remember(overlayHost, circuit) { TracingOverlayHost(overlayHost, circuit) }
}

/**
 * Shows each overlay through [delegate]. Reports the call to the tracers of [circuit], and the
 * content of the overlay through a wrapper.
 */
@OptIn(InternalCircuitApi::class, ReadOnlyOverlayApi::class)
private class TracingOverlayHost(
  private val delegate: OverlayHost,
  private val circuit: Circuit?,
) : OverlayHost {
  override val currentOverlayData: OverlayHostData<Any>?
    get() = delegate.currentOverlayData

  override suspend fun <Result : Any> show(overlay: Overlay<Result>): Result {
    val traced =
      // ContentWithOverlays checks for this type to animate the overlay.
      if (overlay is AnimatedOverlay<Result>) {
        TracedAnimatedOverlay(overlay)
      } else {
        TracedOverlay(overlay)
      }
    return if (circuit == null) {
      delegate.show(traced)
    } else {
      circuit.instrumentedShow(overlay) { delegate.show(traced) }
    }
  }
}

private class TracedOverlay<Result : Any>(private val delegate: Overlay<Result>) : Overlay<Result> {
  @Composable
  override fun Content(navigator: OverlayNavigator<Result>) {
    TracedContent(delegate) { delegate.Content(navigator) }
  }
}

private class TracedAnimatedOverlay<Result : Any>(private val delegate: AnimatedOverlay<Result>) :
  AnimatedOverlay<Result>(delegate.enterTransition, delegate.exitTransition) {
  @Composable
  override fun AnimatedVisibilityScope.AnimatedContent(
    navigator: OverlayNavigator<Result>,
    transitionController: OverlayTransitionController,
  ) {
    TracedContent(delegate) {
      with(delegate) { AnimatedContent(navigator, transitionController) }
    }
  }
}

@OptIn(InternalCircuitApi::class)
@Composable
private fun TracedContent(overlay: Overlay<*>, content: @Composable () -> Unit) {
  InstrumentedContent(overlay) { listener ->
    listener.onBeforeContent()
    content()
    listener.onAfterContent()
  }
}
