// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(
  ExperimentalCircuitApi::class,
  ExperimentalMaterial3Api::class,
  ExperimentalTestApi::class,
)

package com.slack.circuitx.tracing

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.google.common.truth.Truth.assertThat
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.overlay.ContentWithOverlays
import com.slack.circuit.overlay.OverlayNavigator
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuitx.overlays.BottomSheetOverlay
import com.slack.circuitx.tracing.overlays.rememberTracingOverlayHost
import kotlin.test.Test

/** Records a real overlay through `circuitx-tracing-overlays`. */
class OverlayTracingTest {

  @Test
  fun aFlowLinksABottomSheetWithTheScreenInIt() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))
    lateinit var sheet: OverlayNavigator<String>
    var returned: String? = null

    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          val host = rememberTracingOverlayHost()
          ContentWithOverlays(overlayHost = host) { CircuitContent(HomeScreen) }
          LaunchedEffect(Unit) {
            returned =
              host.show(
                BottomSheetOverlay(model = "model", onDismiss = { "dismissed" }) { _, navigator ->
                  sheet = navigator
                  CircuitContent(ChildScreen)
                }
              )
          }
        }
      }
      waitForIdle()
      sheet.finish("done")
      // The sheet returns its result after it is hidden.
      waitUntil { returned != null }

      val events = fixture.events()
      events.paths()
      val shows = events.sections("Circuit.show BottomSheetOverlay")
      assertThat(shows).hasSize(2)
      val flow = shows.first().flowIds
      assertThat(flow).isNotEmpty()
      assertThat(shows.last().flowIds).isEqualTo(flow)
      assertThat(events.sections("Circuit.content BottomSheetOverlay").first().flowIds)
        .isEqualTo(flow)
      assertThat(events.sections("Circuit.content ChildScreen").first().flowIds).isEqualTo(flow)
      assertThat(events.sections("Circuit.content HomeScreen").first().flowIds).isEmpty()
      assertThat(returned).isEqualTo("done")
    }
  }
}
