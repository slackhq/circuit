// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalTestApi::class, ExperimentalCircuitApi::class)

package com.slack.circuitx.tracing

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.tracing.DelicateTracingApi
import androidx.tracing.Tracer
import com.google.common.truth.Truth.assertThat
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.foundation.NavDecoration
import com.slack.circuit.foundation.NavEvent
import com.slack.circuit.foundation.NavigableCircuitContent
import com.slack.circuit.foundation.Navigator
import com.slack.circuit.foundation.NavigatorDefaults
import com.slack.circuit.foundation.navstack.SaveableNavStack
import com.slack.circuit.foundation.navstack.rememberSaveableNavStack
import com.slack.circuit.foundation.rememberCircuitNavigator
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.GoToNavigator
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.rememberAnsweringNavigator
import com.slack.circuit.runtime.screen.PopResult
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuitx.navigation.intercepting.InterceptedResult
import com.slack.circuitx.navigation.intercepting.InterceptingNavigator
import com.slack.circuitx.navigation.intercepting.NavigationContext
import com.slack.circuitx.navigation.intercepting.NavigationInterceptor
import kotlin.test.Test

class NavigationFlowTest {

  @Test
  fun pushFlowsIntoTheFirstCompositionOfTheDestination() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val state = mutableStateOf<TestState>(TestState.Loading)
    val navStack = SaveableNavStack(HomeScreen).traced(tracing)
    val navigator = Navigator(navStack, onRootPop = {})

    runComposeUiTest {
      setNavigableContent(testCircuit(tracing, state), navigator, navStack)
      fixture.clear()

      navigator.goTo(DetailScreen(1))
      waitForIdle()
      state.value = TestState.Loaded(1)
      waitForIdle()

      val events = fixture.events()
      val flow = events.sections("Circuit.push DetailScreen").single().flowIds
      assertThat(flow).isNotEmpty()
      assertThat(events.sections("Circuit.createPresenter DetailScreen").single().flowIds)
        .isEqualTo(flow)
      assertThat(events.sections("Circuit.createUi DetailScreen").single().flowIds).isEqualTo(flow)
      // The flow covers the first present and content sections. Recompositions are not part of it.
      val presents = events.sections("Circuit.present DetailScreen")
      val contents = events.sections("Circuit.content DetailScreen")
      assertThat(presents.map { it.flowIds }).containsExactly(flow, emptyList<Long>()).inOrder()
      assertThat(contents.map { it.flowIds }).containsExactly(flow, emptyList<Long>()).inOrder()
    }
  }

  @Test
  fun popFlowsIntoTheRecomposedPreviousScreen() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val navStack = SaveableNavStack(HomeScreen).traced(tracing)
    val navigator = Navigator(navStack, onRootPop = {})

    runComposeUiTest {
      setNavigableContent(testCircuit(tracing), navigator, navStack)
      navigator.goTo(DetailScreen(1))
      waitForIdle()
      fixture.clear()

      navigator.pop()
      waitForIdle()

      val events = fixture.events()
      val flow = events.sections("Circuit.pop DetailScreen").single().flowIds
      assertThat(flow).isNotEmpty()
      assertThat(events.sections("Circuit.present HomeScreen").first().flowIds).isEqualTo(flow)
      assertThat(events.instants("Circuit.dispose DetailScreen")).hasSize(1)
    }
  }

  @Test
  fun contentWithoutANavigationHasNoFlow() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val navStack = SaveableNavStack(HomeScreen).traced(tracing)
    val navigator = Navigator(navStack, onRootPop = {})

    runComposeUiTest {
      setNavigableContent(testCircuit(tracing), navigator, navStack)

      val events = fixture.events()
      assertThat(events.sections("Circuit.present HomeScreen").single().flowIds).isEmpty()
    }
  }

  @Test
  fun nestedContentDoesNotJoinAnUnclaimedNavigation() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val showChild = mutableStateOf(false)
    val circuit =
      Circuit.Builder()
        .addPresenter<HomeScreen, TestState>(StatePresenter(mutableStateOf(TestState.Loading)))
        .addUi<HomeScreen, TestState> { _, _ ->
          if (showChild.value) {
            CircuitContent(ChildScreen)
          }
        }
        .addPresenter<DetailScreen, TestState>(StatePresenter(mutableStateOf(TestState.Loading)))
        .addUi<DetailScreen, TestState> { _, _ -> }
        .addStaticUi<ChildScreen, CircuitUiState> { _, _ -> }
        .addTracing(tracing)
        .build()
    val navStack = SaveableNavStack(HomeScreen).traced(tracing)
    val navigator = Navigator(navStack, onRootPop = {})

    runComposeUiTest {
      setNavigableContent(circuit, navigator, navStack, decoration = AllRecordsDecoration)
      navigator.goTo(DetailScreen(1))
      waitForIdle()
      fixture.clear()

      // The home screen stayed composed, so nothing claims the flow of this pop.
      navigator.pop()
      waitForIdle()
      showChild.value = true
      waitForIdle()

      val events = fixture.events()
      assertThat(events.sections("Circuit.pop DetailScreen").single().flowIds).isNotEmpty()
      assertThat(events.sections("Circuit.content ChildScreen").single().flowIds).isEmpty()
    }
  }

  @Test
  fun contentCreatedAfterTheClaimWindowHasNoFlow() = traceTest { fixture ->
    var now = 0L
    val tracing = CircuitTracing(tracer = { fixture.tracer }, nanoTime = { now })
    val navStack = SaveableNavStack(HomeScreen).traced(tracing)
    val navigator = Navigator(navStack, onRootPop = {})

    runComposeUiTest {
      setNavigableContent(testCircuit(tracing), navigator, navStack)
      fixture.clear()

      navigator.goTo(DetailScreen(1))
      now += CLAIM_WINDOW_NANOS + 1
      waitForIdle()

      val events = fixture.events()
      assertThat(events.sections("Circuit.push DetailScreen").single().flowIds).isNotEmpty()
      assertThat(events.sections("Circuit.present DetailScreen").single().flowIds).isEmpty()
    }
  }

  @Test
  @OptIn(DelicateTracingApi::class)
  fun defaultInstanceRecordsToTheGlobalTracer() = traceTest { fixture ->
    Tracer.setGlobalTracer(fixture.tracer)
    try {
      val circuit =
        Circuit.Builder()
          .addPresenter<HomeScreen, TestState>(StatePresenter(mutableStateOf(TestState.Loading)))
          .addUi<HomeScreen, TestState> { _, _ -> }
          .addPresenter<DetailScreen, TestState>(StatePresenter(mutableStateOf(TestState.Loading)))
          .addUi<DetailScreen, TestState> { _, _ -> }
          .addTracing()
          .build()
      lateinit var navigator: Navigator

      runComposeUiTest {
        // This is the setup from the docs, with no CircuitTracing instance passed anywhere.
        setContent {
          CircuitCompositionLocals(circuit) {
            val navStack = rememberTracingNavStack(rememberSaveableNavStack(root = HomeScreen))
            navigator = rememberCircuitNavigator(navStack, onRootPop = {})
            NavigableCircuitContent(
              navigator = navigator,
              navStack = navStack,
              decoration = NavigatorDefaults.EmptyDecoration,
            )
          }
        }
        waitForIdle()
        fixture.clear()

        navigator.goTo(DetailScreen(1))
        waitForIdle()

        val events = fixture.events()
        val flow = events.sections("Circuit.push DetailScreen").single().flowIds
        assertThat(flow).isNotEmpty()
        assertThat(events.sections("Circuit.content DetailScreen").single().flowIds).isEqualTo(flow)
      }
    } finally {
      Tracer.resetGlobalTracer()
    }
  }

  @Test
  fun rememberTracingNavStackUsesTheInstanceOfTheLocalCircuit() = traceTest { fixture ->
    val circuit = testCircuit(CircuitTracing(tracer = { fixture.tracer }))
    lateinit var navigator: Navigator

    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          val navStack = rememberTracingNavStack(rememberSaveableNavStack(HomeScreen))
          navigator = rememberCircuitNavigator(navStack, onRootPop = {})
          NavigableCircuitContent(navigator, navStack)
        }
      }
      waitForIdle()
      navigator.goTo(DetailScreen(1))
      waitForIdle()

      val events = fixture.events()
      val flow = events.sections("Circuit.push DetailScreen").single().flowIds
      assertThat(flow).isNotEmpty()
      assertThat(events.sections("Circuit.present DetailScreen").first().flowIds).isEqualTo(flow)
    }
  }

  @Test
  fun answeringNavigatorPushIsRecorded() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val navStack = SaveableNavStack(HomeScreen).traced(tracing)
    val navigator = Navigator(navStack, onRootPop = {})
    lateinit var answeringNavigator: GoToNavigator
    val circuit =
      testCircuit(tracing)
        .newBuilder()
        .apply {
          // Registered first so it wins over the HomeScreen presenter from testCircuit().
          presenterFactories.add(0) { screen, homeNavigator, _ ->
            if (screen is HomeScreen) {
              AnsweringPresenter(homeNavigator) { answeringNavigator = it }
            } else {
              null
            }
          }
        }
        .build()

    runComposeUiTest {
      setNavigableContent(circuit, navigator, navStack)
      fixture.clear()

      // The answering navigator pushes to the stack directly, past the Navigator.
      answeringNavigator.goTo(DetailScreen(1))
      waitForIdle()

      val events = fixture.events()
      val flow = events.sections("Circuit.push DetailScreen").single().flowIds
      assertThat(events.sections("Circuit.content DetailScreen").first().flowIds).isEqualTo(flow)
    }
  }

  @Test
  fun interceptedNavigationRecordsTheRewrittenPush() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val navStack = SaveableNavStack(HomeScreen).traced(tracing)
    val navigator =
      InterceptingNavigator(
        delegate = Navigator(navStack, onRootPop = {}),
        interceptors = listOf(RedirectToDetailTwo),
      )

    runComposeUiTest {
      setNavigableContent(testCircuit(tracing), navigator, navStack)
      fixture.clear()

      navigator.goTo(DetailScreen(1))
      waitForIdle()

      assertThat(navStack.currentRecord?.screen).isEqualTo(DetailScreen(2))
      assertThat(fixture.events().sections("Circuit.push DetailScreen")).hasSize(1)
    }
  }
}

private fun ComposeUiTest.setNavigableContent(
  circuit: Circuit,
  navigator: Navigator,
  navStack: NavStack<SaveableNavStack.Record>,
  decoration: NavDecoration = NavigatorDefaults.EmptyDecoration,
) {
  setContent {
    CircuitCompositionLocals(circuit) {
      NavigableCircuitContent(navigator = navigator, navStack = navStack, decoration = decoration)
    }
  }
  waitForIdle()
}

/** Keeps every record of the stack composed, like a decoration that shows more than one pane. */
private object AllRecordsDecoration : NavDecoration {
  @Composable
  override fun <T : NavArgument> DecoratedContent(
    args: NavStackList<T>,
    navigator: Navigator,
    modifier: Modifier,
    content: @Composable (T) -> Unit,
  ) {
    Box(modifier) {
      for (arg in args) {
        key(arg.key) { content(arg) }
      }
    }
  }
}

private data object TestResult : PopResult

/** Hands its answering navigator to [onNavigator], so a test can navigate with it. */
private class AnsweringPresenter(
  private val navigator: Navigator,
  private val onNavigator: (GoToNavigator) -> Unit,
) : Presenter<TestState> {
  @Composable
  override fun present(): TestState {
    onNavigator(rememberAnsweringNavigator<TestResult>(navigator) {})
    return TestState.Loading
  }
}

/** Rewrites a `goTo` of the first detail screen to the second one. */
private object RedirectToDetailTwo : NavigationInterceptor {
  override fun goTo(screen: Screen, navigationContext: NavigationContext): InterceptedResult {
    return if (screen == DetailScreen(1)) {
      InterceptedResult.Rewrite(NavEvent.GoTo(DetailScreen(2)))
    } else {
      InterceptedResult.Skipped
    }
  }
}
