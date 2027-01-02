// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalTestApi::class, InternalCircuitApi::class)

package com.slack.circuitx.tracing

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.Dialog
import com.google.common.truth.Truth.assertThat
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.foundation.InstrumentedContent
import com.slack.circuit.foundation.instrumentedShow
import com.slack.circuit.runtime.InternalCircuitApi
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest

class ShowTracingTest {

  /**
   * Shows a dialog as an overlay host does. The dialog composes its content in a window of its own,
   * so only a flow can link that content with the call.
   */
  @Test
  fun aFlowLinksTheCallTheContentAndTheResult() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))
    val source = Settings()
    val result = CompletableDeferred<String>()
    var returned: String? = null
    var shown by mutableStateOf(false)

    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          LaunchedEffect(Unit) {
            returned =
              circuit.instrumentedShow(source) {
                shown = true
                result.await().also { shown = false }
              }
          }
          if (shown) {
            InstrumentedContent(source) { listener ->
              listener.onBeforeContent()
              Dialog(onDismissRequest = {}) { CircuitContent(ChildScreen) }
              listener.onAfterContent()
            }
          }
        }
      }
      waitForIdle()

      // The section closes while the call is suspended.
      val open = fixture.events()
      open.paths()
      val flow = open.sections("Circuit.show Settings").single().flowIds
      assertThat(flow).isNotEmpty()
      assertThat(open.sections("Circuit.content Settings").first().flowIds).isEqualTo(flow)
      assertThat(open.sections("Circuit.content ChildScreen").first().flowIds).isEqualTo(flow)

      fixture.clear()
      result.complete("done")
      waitForIdle()

      val closed = fixture.events()
      assertThat(closed.sections("Circuit.show Settings").single().flowIds).isEqualTo(flow)
      assertThat(returned).isEqualTo("done")
    }
  }

  @Test
  fun contentThatIsNotIncludedIsShownAndNotRecorded() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer }, includeContent = { it !is Settings })
    val circuit = testCircuit(tracing)
    val source = Settings()
    var shown by mutableStateOf(false)
    var returned: String? = null

    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          LaunchedEffect(Unit) {
            returned =
              circuit.instrumentedShow(source) {
                shown = true
                "done"
              }
          }
          if (shown) {
            InstrumentedContent(source) { listener ->
              listener.onBeforeContent()
              CircuitContent(ChildScreen)
              listener.onAfterContent()
            }
          }
        }
      }
      waitForIdle()

      val events = fixture.events()
      assertThat(returned).isEqualTo("done")
      assertThat(events.paths().filter { "Settings" in it }).isEmpty()
      // Its screen is recorded, and has no call to link to.
      assertThat(events.sections("Circuit.content ChildScreen").first().flowIds).isEmpty()
    }
  }

  @Test
  fun aScreenThatEntersLaterDoesNotJoinTheFlow() = traceTest { fixture ->
    var now = 0L
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }, nanoTime = { now }))
    val source = Settings()
    var shown by mutableStateOf(false)
    var late by mutableStateOf(false)

    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          LaunchedEffect(Unit) {
            circuit.instrumentedShow(source) {
              shown = true
              awaitCancellation()
            }
          }
          if (shown) {
            InstrumentedContent(source) {
              CircuitContent(ChildScreen)
              if (late) {
                CircuitContent(HomeScreen)
              }
            }
          }
        }
      }
      waitForIdle()
      now = CLAIM_WINDOW_NANOS + 1
      late = true
      waitForIdle()

      val events = fixture.events()
      assertThat(events.sections("Circuit.content ChildScreen").first().flowIds).isNotEmpty()
      assertThat(events.sections("Circuit.content HomeScreen").first().flowIds).isEmpty()
    }
  }

  @Test
  fun aCancelledCallIsNotRecordedAsAnException() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))
    var present by mutableStateOf(true)
    var cancelled = false

    runComposeUiTest {
      setContent {
        if (present) {
          LaunchedEffect(Unit) {
            try {
              circuit.instrumentedShow(Settings()) { awaitCancellation() }
            } catch (e: CancellationException) {
              cancelled = true
              throw e
            }
          }
        }
      }
      waitForIdle()
      present = false
      waitForIdle()

      assertThat(cancelled).isTrue()
      val events = fixture.events()
      assertThat(events.sections("Circuit.show Settings")).hasSize(2)
      assertThat(events.filter { it.type == TRACE_EVENT_INSTANT }).isEmpty()
    }
  }

  @Test
  fun aFailedCallClosesItsSectionAndThrows() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))

    runTest {
      assertFailsWith<IllegalStateException> {
        circuit.instrumentedShow(Settings()) { error("failed") }
      }
    }

    // An open section fails here.
    assertThat(fixture.events().paths()).containsExactly("Circuit.show Settings")
  }

  @Test
  fun aDisabledCategoryRunsTheCallWithoutEvents() {
    TraceDriverFixture(isCategoryEnabled = { false }).use { fixture ->
      val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))
      var returned: String? = null

      runComposeUiTest {
        setContent {
          LaunchedEffect(Unit) { returned = circuit.instrumentedShow(Settings()) { "done" } }
        }
        waitForIdle()

        assertThat(returned).isEqualTo("done")
        assertThat(fixture.events()).isEmpty()
      }
    }
  }
}
