// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalTestApi::class, ExperimentalCircuitApi::class, InternalCircuitApi::class)

package com.slack.circuitx.tracing.overlays

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.foundation.CircuitInstrumentation
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.overlay.AnimatedOverlay
import com.slack.circuit.overlay.ContentWithOverlays
import com.slack.circuit.overlay.Overlay
import com.slack.circuit.overlay.OverlayHost
import com.slack.circuit.overlay.OverlayNavigator
import com.slack.circuit.overlay.OverlayTransitionController
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.screen.StaticScreen
import com.slack.circuitx.overlays.BottomSheetOverlay
import com.slack.circuitx.routetracer.RouteEvent
import com.slack.circuitx.routetracer.RouteTracer
import com.slack.circuitx.routetracer.addRouteTracer
import kotlin.test.Test
import kotlin.test.assertEquals

class TracingOverlayHostTest {
  private data object HomeScreen : StaticScreen

  private data object SheetScreen : StaticScreen

  /** Shows [SheetScreen] and keeps its navigator, so a test can finish it. */
  private class SheetOverlay : AnimatedOverlay<String>(fadeIn(), fadeOut()) {
    lateinit var navigator: OverlayNavigator<String>

    @Composable
    override fun AnimatedVisibilityScope.AnimatedContent(
      navigator: OverlayNavigator<String>,
      transitionController: OverlayTransitionController,
    ) {
      this@SheetOverlay.navigator = navigator
      CircuitContent(SheetScreen)
    }
  }

  private class PlainOverlay : Overlay<String> {
    @Composable
    override fun Content(navigator: OverlayNavigator<String>) {
      LaunchedEffect(Unit) { navigator.finish("plain") }
    }
  }

  private val results = mutableListOf<String>()
  private val tracer = RouteTracer()
  private val log = mutableListOf<String>()
  private val circuit: Circuit =
    Circuit.Builder()
      .addStaticUi<HomeScreen, CircuitUiState> { _, _ -> }
      .addStaticUi<SheetScreen, CircuitUiState> { _, _ -> }
      .addRouteTracer(tracer)
      .addEventListenerFactory(LoggingInstrumentation(log))
      .build()

  @Test
  fun anAnimatedOverlayIsReportedUntilItsExitEnds() = runComposeUiTest {
    val overlay = SheetOverlay()
    show(overlay)
    assertEquals(
      listOf("begin SheetOverlay", "begin SheetScreen", "end SheetScreen", "end SheetOverlay"),
      log.filter { "Sheet" in it && "show" !in it }.take(4),
    )

    // The screen in the overlay is nested in it, and both are in the tree next to the app.
    assertEquals("HomeScreen | SheetOverlay [SheetScreen]", route())

    mainClock.autoAdvance = false
    overlay.navigator.finish("done")
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeByFrame()
    // The exit animation still shows the content.
    assertEquals("HomeScreen | SheetOverlay [SheetScreen]", route())

    mainClock.autoAdvance = true
    waitForIdle()
    assertEquals("HomeScreen", route())
    assertEquals(listOf("done"), results)
    assertEquals(1, log.count { it == "dispose SheetOverlay" })
    assertEquals(log.count { it.startsWith("begin") }, log.count { it.startsWith("end") })
  }

  @Test
  fun aPlainOverlayIsReportedAndReturnsItsResult() = runComposeUiTest {
    show(PlainOverlay())

    assertEquals(
      listOf(
        "show PlainOverlay",
        "begin PlainOverlay",
        "end PlainOverlay",
        "shown PlainOverlay",
        "dispose PlainOverlay",
      ),
      log.distinct().filter { "PlainOverlay" in it },
    )
    assertEquals(
      listOf("show PlainOverlay", "close PlainOverlay"),
      tracer.snapshot().events.filterIsInstance<RouteEvent.Mark>().map { it.name },
    )
    assertEquals(listOf("plain"), results)
  }

  @Test
  fun aScreenInABottomSheetIsNestedInTheSheet() = runComposeUiTest {
    show(BottomSheetOverlay(model = "model") { _, _ -> CircuitContent(SheetScreen) })

    assertEquals("HomeScreen | BottomSheetOverlay [SheetScreen]", route())
    // The sheet composes its content in a window of its own, after its own content call ends.
    assertEquals(
      listOf(
        "begin BottomSheetOverlay",
        "end BottomSheetOverlay",
        "begin SheetScreen",
        "end SheetScreen",
      ),
      log.filter { "Sheet" in it && "show" !in it }.take(4),
    )
  }

  @Test
  fun aCircuitWithoutATracerShowsOverlays() = runComposeUiTest {
    val plain = Circuit.Builder().addStaticUi<HomeScreen, CircuitUiState> { _, _ -> }.build()
    show(PlainOverlay(), plain)

    assertEquals(listOf("plain"), results)
    assertEquals(emptyList(), log)
  }

  private fun ComposeUiTest.show(
    overlay: Overlay<String>,
    circuit: Circuit = this@TracingOverlayHostTest.circuit,
  ) {
    setContent {
      CircuitCompositionLocals(circuit) {
        val host: OverlayHost = rememberTracingOverlayHost()
        ContentWithOverlays(overlayHost = host) { CircuitContent(HomeScreen) }
        LaunchedEffect(Unit) { results += host.show(overlay) }
      }
    }
    waitForIdle()
  }

  private fun route(): String = tracer.current.value.toPathString()
}

/** Writes the show calls and the content events of each source to [log]. */
@OptIn(InternalCircuitApi::class)
private class LoggingInstrumentation(private val log: MutableList<String>) :
  CircuitInstrumentation {
  override fun create(screen: Screen, context: CircuitContext) = listener(screen)

  override fun createForContent(source: Any, context: CircuitContext) = listener(source)

  override suspend fun <Result> traceShow(source: Any, show: suspend () -> Result): Result {
    log += "show ${source::class.simpleName}"
    return show().also { log += "shown ${source::class.simpleName}" }
  }

  private fun listener(source: Any) =
    object : EventListener {
      private val name = source::class.simpleName

      override fun onBeforeContent() {
        log += "begin $name"
      }

      override fun onAfterContent() {
        log += "end $name"
      }

      override fun dispose() {
        log += "dispose $name"
      }
    }
}
