// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalTestApi::class)

package com.slack.circuitx.tracing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.tracing.DelicateTracingApi
import androidx.tracing.Tracer
import com.google.common.truth.Truth.assertThat
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.foundation.InstrumentedContent
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.InternalCircuitApi
import kotlin.test.Test

class CircuitTracingTest {

  @Test
  fun firstCompositionRecordsCreationPresentAndContentSections() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))

    runComposeUiTest {
      setContent { CircuitContent(HomeScreen, circuit = circuit) }
      waitForIdle()

      assertThat(fixture.events().paths())
        .containsExactly(
          "Circuit.createPresenter HomeScreen",
          "Circuit.createUi HomeScreen",
          "Circuit.present HomeScreen",
          "Circuit.content HomeScreen",
          "Circuit.state HomeScreen: Loading",
        )
        .inOrder()
    }
  }

  @Test
  fun recompositionRecordsNumberedSections() = traceTest { fixture ->
    val state = mutableStateOf<TestState>(TestState.Loading)
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }), state)

    runComposeUiTest {
      setContent { CircuitContent(HomeScreen, circuit = circuit) }
      waitForIdle()
      state.value = TestState.Loaded(1)
      waitForIdle()

      val events = fixture.events()
      assertThat(events.sections("Circuit.present HomeScreen").map { it.metadata["count"] })
        .containsExactly(1L, 2L)
        .inOrder()
      assertThat(events.sections("Circuit.content HomeScreen").map { it.metadata["count"] })
        .containsExactly(1L, 2L)
        .inOrder()
      // Presenters and UIs are created once.
      assertThat(events.sections("Circuit.createPresenter HomeScreen")).hasSize(1)
      assertThat(events.sections("Circuit.createUi HomeScreen")).hasSize(1)
    }
  }

  @Test
  fun stateInstantIsRecordedWhenTheStateClassChanges() = traceTest { fixture ->
    val state = mutableStateOf<TestState>(TestState.Loading)
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }), state)

    runComposeUiTest {
      setContent { CircuitContent(HomeScreen, circuit = circuit) }
      waitForIdle()
      state.value = TestState.Loaded(1)
      waitForIdle()
      // Another instance of the same class is not a milestone.
      state.value = TestState.Loaded(2)
      waitForIdle()

      val events = fixture.events()
      assertThat(events.filter { it.type == TRACE_EVENT_INSTANT }.map { it.name })
        .containsExactly("Circuit.state HomeScreen: Loading", "Circuit.state HomeScreen: Loaded")
        .inOrder()
      assertThat(events.sections("Circuit.present HomeScreen")).hasSize(3)
    }
  }

  @Test
  fun nestedContentNestsInsideTheParentContentSection() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val circuit =
      Circuit.Builder()
        .addPresenter<HomeScreen, TestState>(StatePresenter(mutableStateOf(TestState.Loading)))
        .addUi<HomeScreen, TestState> { _, _ -> CircuitContent(ChildScreen) }
        .addStaticUi<ChildScreen, CircuitUiState> { _, _ -> }
        .addTracing(tracing)
        .build()

    runComposeUiTest {
      // The nested content reads its Circuit from the composition.
      setContent { CircuitCompositionLocals(circuit) { CircuitContent(HomeScreen) } }
      waitForIdle()

      val paths = fixture.events().paths()
      assertThat(paths)
        .containsAtLeast(
          "Circuit.content HomeScreen",
          "Circuit.content HomeScreen > Circuit.createUi ChildScreen",
          "Circuit.content HomeScreen > Circuit.content ChildScreen",
        )
        .inOrder()
    }
  }

  @OptIn(InternalCircuitApi::class)
  @Test
  fun contentWithoutAScreenIsNamedByItsClass() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))

    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          InstrumentedContent(Settings()) { listener ->
            listener.onBeforeContent()
            CircuitContent(ChildScreen)
            listener.onAfterContent()
          }
        }
      }
      waitForIdle()

      assertThat(fixture.events().paths())
        .containsAtLeast(
          "Circuit.content Settings",
          "Circuit.content Settings > Circuit.content ChildScreen",
        )
        .inOrder()
    }
  }

  @Test
  fun unavailableContentRecordsWhatIsMissing() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))

    runComposeUiTest {
      setContent {
        CircuitContent(MissingScreen, circuit = circuit, unavailableContent = { _, _ -> })
      }
      waitForIdle()

      val unavailable = fixture.events().instants("Circuit.unavailable MissingScreen").single()
      assertThat(unavailable.metadata).containsExactly("presenter", false, "ui", false)
    }
  }

  @Test
  fun leavingCompositionRecordsDispose() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))
    var show by mutableStateOf(true)

    runComposeUiTest {
      setContent {
        if (show) {
          CircuitContent(HomeScreen, circuit = circuit)
        }
      }
      waitForIdle()
      fixture.clear()
      show = false
      waitForIdle()

      assertThat(fixture.events().paths()).containsExactly("Circuit.dispose HomeScreen")
    }
  }

  @Test
  fun disposeClosesASectionThatAThrowingCallLeftOpen() = traceTest { fixture ->
    val listener =
      CircuitTracing(tracer = { fixture.tracer }).create(HomeScreen, CircuitContext.EMPTY)

    // No onAfterPresent() follows, as when present() throws.
    listener.onBeforePresent()
    listener.dispose()

    assertThat(fixture.events().paths())
      .containsExactly("Circuit.present HomeScreen", "Circuit.dispose HomeScreen")
      .inOrder()
  }

  @Test
  @OptIn(DelicateTracingApi::class)
  fun aGlobalTracerThatIsInstalledLaterReceivesEvents() = traceTest { fixture ->
    val listener = CircuitTracing().create(HomeScreen, CircuitContext.EMPTY)

    Tracer.setGlobalTracer(fixture.tracer)
    try {
      listener.onBeforePresent()
      listener.onAfterPresent()

      assertThat(fixture.events().paths()).containsExactly("Circuit.present HomeScreen")
    } finally {
      Tracer.resetGlobalTracer()
    }
  }

  @Test
  fun disabledCategoryRecordsNothing() {
    TraceDriverFixture(isCategoryEnabled = { it != CircuitTracing.CATEGORY }).use { fixture ->
      val state = mutableStateOf<TestState>(TestState.Loading)
      val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }), state)

      runComposeUiTest {
        setContent { CircuitContent(HomeScreen, circuit = circuit) }
        waitForIdle()
        state.value = TestState.Loaded(1)
        waitForIdle()

        assertThat(fixture.events()).isEmpty()
      }
    }
  }

  @Test
  fun defaultScreenNameIncludesEnclosingClasses() = traceTest { fixture ->
    val circuit =
      Circuit.Builder()
        .addStaticUi<Settings.AboutScreen, CircuitUiState> { _, _ -> }
        .addTracing(CircuitTracing(tracer = { fixture.tracer }))
        .build()

    runComposeUiTest {
      setContent { CircuitContent(Settings.AboutScreen, circuit = circuit) }
      waitForIdle()

      assertThat(fixture.events().paths()).contains("Circuit.content Settings.AboutScreen")
    }
  }

  @Test
  fun customScreenNameReplacesTheDefault() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer }, screenName = { "home" })
    val circuit = testCircuit(tracing)

    runComposeUiTest {
      setContent { CircuitContent(HomeScreen, circuit = circuit) }
      waitForIdle()

      assertThat(fixture.events().paths()).contains("Circuit.present home")
    }
  }
}
