// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalTestApi::class, ExperimentalCircuitApi::class, InternalCircuitApi::class)

package com.slack.circuit.subcircuit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.foundation.CircuitInstrumentation
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.screen.StaticScreen
import com.slack.circuitx.routetracer.RouteTracer
import com.slack.circuitx.routetracer.addRouteTracer
import kotlin.test.Test
import kotlin.test.assertEquals

class SubCircuitTracingTest {
  private data object HomeScreen : StaticScreen

  /** Its UI shows [ItemScreen]. */
  private data object CardScreen : SubScreen<SubCircuitOuterEvent>

  private data object ItemScreen : SubScreen<SubCircuitOuterEvent>

  private data class CountState(val count: Int) : SubCircuitUiState

  private val count = mutableIntStateOf(1)
  private val rendered = mutableListOf<Int>()

  private val presenter =
    object : SubPresenter<SubCircuitOuterEvent, CountState> {
      @Composable
      override fun present(outerEventSink: (SubCircuitOuterEvent) -> Unit): CountState =
        CountState(count.intValue)
    }

  private val cardUi =
    SubUi<CountState> { state, _ ->
      rendered += state.count
      SubCircuitContent(ItemScreen, outerEventSink = {})
    }

  private val tracer = RouteTracer()
  private val log = mutableListOf<String>()
  private val states = mutableListOf<String>()

  @Test
  fun thePresenterAndTheUiAreReportedApart() = runComposeUiTest {
    setHomeContent(subCircuit()) {
      SubCircuitContent(CardScreen, outerEventSink = {})
    }

    assertEquals("HomeScreen [CardScreen [ItemScreen]]", tracer.current.value.toPathString())
    val first =
      listOf(
        "beforePresent CardScreen",
        "afterPresent CardScreen",
        "beforeContent CardScreen",
        "beforePresent ItemScreen",
        "afterPresent ItemScreen",
        "beforeContent ItemScreen",
        "afterContent ItemScreen",
        "afterContent CardScreen",
      )
    assertEquals(first, log)
    assertEquals(listOf("CardScreen CountState(count=1)", "ItemScreen CountState(count=1)"), states)

    log.clear()
    count.intValue = 2
    waitForIdle()
    // Compose decides the order in which the two recompose.
    assertEquals(first.sorted(), log.sorted())
    assertEquals(listOf(1, 2), rendered)
  }

  @Test
  fun aGivenPresenterAndUiAreReported() = runComposeUiTest {
    setHomeContent(subCircuit()) {
      SubCircuitContent(ItemScreen, presenter, SubUi { _, _ -> }, outerEventSink = {})
    }

    assertEquals("HomeScreen [ItemScreen]", tracer.current.value.toPathString())
    assertEquals(4, log.size)
  }

  @Test
  fun aSubCircuitWorksWithoutACircuit() = runComposeUiTest {
    val subCircuit = subCircuit()
    setContent {
      CompositionLocalProvider(LocalSubCircuit provides subCircuit) {
        SubCircuitContent(CardScreen, outerEventSink = {})
      }
    }
    waitForIdle()

    assertEquals(listOf(1), rendered)
    assertEquals(emptyList(), log)
  }

  private fun subCircuit(): SubCircuit =
    SubCircuit.builder()
      .addPresenterFactory { presenter }
      .addUiFactory { screen ->
        if (screen == CardScreen) cardUi else SubUi<CountState> { _, _ -> }
      }
      .build()

  /** Shows [content] in the UI of [HomeScreen]. */
  private fun ComposeUiTest.setHomeContent(
    subCircuit: SubCircuit,
    content: @Composable () -> Unit,
  ) {
    val circuit =
      Circuit.Builder()
        .addStaticUi<HomeScreen, CircuitUiState> { _, _ -> content() }
        .addRouteTracer(tracer)
        .addEventListenerFactory(LoggingInstrumentation(log, states))
        .build()
    setContent {
      CircuitCompositionLocals(circuit) {
        CompositionLocalProvider(LocalSubCircuit provides subCircuit) { CircuitContent(HomeScreen) }
      }
    }
    waitForIdle()
  }
}

/** Writes the calls of content without a [Screen] to [log], and its states to [states]. */
@OptIn(InternalCircuitApi::class)
private class LoggingInstrumentation(
  private val log: MutableList<String>,
  private val states: MutableList<String>,
) : CircuitInstrumentation {
  override fun create(screen: Screen, context: CircuitContext): EventListener = EventListener.NONE

  override fun createForContent(source: Any, context: CircuitContext): EventListener =
    object : EventListener {
      override fun onBeforePresent() {
        log += "beforePresent $source"
      }

      override fun onAfterPresent() {
        log += "afterPresent $source"
      }

      override fun onBeforeContent() {
        log += "beforeContent $source"
      }

      override fun onAfterContent() {
        log += "afterContent $source"
      }

      override fun onState(state: CircuitUiState) {
        states += "$source $state"
      }
    }
}
