// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalTestApi::class, ExperimentalCircuitApi::class)

package com.slack.circuitx.tracing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.google.common.truth.Truth.assertThat
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.foundation.circuit
import com.slack.circuit.foundation.traced
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.ui.ui
import kotlin.test.Test
import kotlin.test.assertFailsWith

class PresenterTracingTest {

  @Test
  fun aTracedDependencyNestsInThePresenterThatRunsIt() = traceTest { fixture ->
    val state = mutableStateOf<TestState>(TestState.Loading)
    val circuit = parentCircuit(fixture) { _, _ -> ParentPresenter(StatePresenter(state).traced()) }

    runComposeUiTest {
      setContent { CircuitCompositionLocals(circuit) { CircuitContent(HomeScreen) } }
      waitForIdle()
      fixture.clear()
      state.value = TestState.Loaded(1)
      waitForIdle()

      assertThat(fixture.events().paths())
        .containsExactly(
          "Circuit.present HomeScreen",
          "Circuit.present HomeScreen > Circuit.present StatePresenter",
          "Circuit.content HomeScreen",
          "Circuit.state StatePresenter: Loaded",
          "Circuit.state HomeScreen: Loaded",
        )
        .inOrder()
    }
  }

  @Test
  fun aPresenterThatIsNotIncludedIsRunAndNotRecorded() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer }, includeContent = { it != "Skipped" })
    val state = mutableStateOf<TestState>(TestState.Loading)
    val circuit =
      parentCircuit(fixture, tracing) { _, _ ->
        ParentPresenter(ParentPresenter(StatePresenter(state).traced("Kept")).traced("Skipped"))
      }

    runComposeUiTest {
      setContent { CircuitCompositionLocals(circuit) { CircuitContent(HomeScreen) } }
      waitForIdle()

      val events = fixture.events()
      // The presenter inside the skipped one is recorded in the closest section.
      assertThat(events.paths()).contains("Circuit.present HomeScreen > Circuit.present Kept")
      assertThat(events.paths().filter { "Skipped" in it }).isEmpty()
    }
  }

  @Test
  fun aPresenterThatAnotherPresenterResolvesIsRecordedByScreen() = traceTest { fixture ->
    val circuit =
      parentCircuit(fixture) { navigator, context ->
        @Suppress("UNCHECKED_CAST")
        val child =
          context.circuit.presenter(DetailScreen(1), navigator, context) as Presenter<TestState>
        ParentPresenter(child)
      }

    runComposeUiTest {
      setContent { CircuitCompositionLocals(circuit) { CircuitContent(HomeScreen) } }
      waitForIdle()

      val paths = fixture.events().paths()
      assertThat(paths).contains("Circuit.present HomeScreen > Circuit.present DetailScreen")
      // The presenter that the content runs has one section.
      assertThat(paths.filter { it.startsWith("Circuit.present") }).hasSize(2)
    }
  }

  @Test
  fun aTracedPresenterThatThrowsLeavesNoOpenSection() = traceTest { fixture ->
    val circuit =
      parentCircuit(fixture) { _, _ -> ParentPresenter(ThrowingPresenter.traced("Child")) }

    runComposeUiTest {
      val failure =
        assertFailsWith<IllegalStateException> {
          setContent { CircuitCompositionLocals(circuit) { CircuitContent(HomeScreen) } }
          waitForIdle()
        }
      assertThat(failure).hasMessageThat().isEqualTo("present failed")
      // paths() fails if a section is still open.
      assertThat(fixture.events().paths())
        .contains("Circuit.present HomeScreen > Circuit.present Child")
    }
  }

  @Test
  fun contentWithAGivenPresenterAndUiIsRecorded() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))

    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          CircuitContent(
            HomeScreen,
            StatePresenter(mutableStateOf(TestState.Loading)),
            ui<TestState> { _, _ -> },
          )
        }
      }
      waitForIdle()

      assertThat(fixture.events().paths())
        .containsExactly(
          "Circuit.present HomeScreen",
          "Circuit.content HomeScreen",
          "Circuit.state HomeScreen: Loading",
        )
        .inOrder()
    }
  }

  /** Returns a traced circuit where [createParent] makes the presenter of [HomeScreen]. */
  private fun parentCircuit(
    fixture: TraceDriverFixture,
    tracing: CircuitTracing = CircuitTracing(tracer = { fixture.tracer }),
    createParent: (Navigator, CircuitContext) -> Presenter<TestState>,
  ): Circuit =
    Circuit.Builder()
      .addPresenter<HomeScreen, TestState> { _, navigator, context ->
        createParent(navigator, context)
      }
      .addUi<HomeScreen, TestState> { _, _ -> }
      .addPresenter<DetailScreen, TestState>(StatePresenter(mutableStateOf(TestState.Loading)))
      .addTracing(tracing)
      .build()
}

/** Emits the state of [child], as a presenter that combines other presenters does. */
private class ParentPresenter(private val child: Presenter<TestState>) : Presenter<TestState> {
  @Composable override fun present(): TestState = child.present()
}

private object ThrowingPresenter : Presenter<TestState> {
  @Composable override fun present(): TestState = error("present failed")
}
