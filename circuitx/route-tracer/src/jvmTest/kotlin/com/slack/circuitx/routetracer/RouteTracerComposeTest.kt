// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(
  ExperimentalCircuitApi::class,
  ExperimentalTestApi::class,
  InternalCircuitApi::class,
)

package com.slack.circuitx.routetracer

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.CircuitContent
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.foundation.InstrumentedContent
import com.slack.circuit.foundation.NavDecoration
import com.slack.circuit.foundation.NavigableCircuitContent
import com.slack.circuit.foundation.Navigator
import com.slack.circuit.foundation.NavigatorDefaults
import com.slack.circuit.foundation.instrumentedShow
import com.slack.circuit.foundation.navstack.SaveableNavStack
import com.slack.circuit.foundation.traced
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.Navigator.StateOptions
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.presenter.presenterOf
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuitx.routetracer.RouteTransition.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Runs the tracer against real `NavigableCircuitContent` and `CircuitContent`. */
class RouteTracerComposeTest {

  private data object Home : Screen

  private data object Inbox : Screen

  private data object Thread : Screen

  private data object Settings : Screen

  /** Shows a nested [CircuitContent] and a nested navigation. */
  private data object Dashboard : Screen

  private data object Pane : Screen

  private data object Account : Screen

  /** Its presenter throws in its first composition. */
  private data object Broken : Screen

  /** Shows more nested content than the tracer keeps abandoned screens, and then [Broken]. */
  private data object Crowded : Screen

  /** No presenter and no UI are registered for it. */
  private data object Unknown : Screen

  private data object State : CircuitUiState

  private val tracer = RouteTracer()
  private val innerStack = SaveableNavStack(Account)

  private val circuit: Circuit =
    Circuit.Builder()
      .addRouteTracer(tracer)
      .addPresenterFactory { screen, _, _ ->
        when (screen) {
          Broken -> presenterOf { error("present failed") }
          Unknown -> null
          else -> presenterOf { State }
        }
      }
      .addUiFactory { screen, _ ->
        when (screen) {
          Unknown -> null
          Dashboard ->
            com.slack.circuit.runtime.ui.ui<State> { _, modifier ->
              Box(modifier) {
                CircuitContent(Pane)
                NavigableCircuitContent(
                  navigator = Navigator(innerStack, onRootPop = {}),
                  navStack = innerStack,
                  decoration = NavigatorDefaults.EmptyDecoration,
                )
              }
            }
          Crowded ->
            com.slack.circuit.runtime.ui.ui<State> { _, _ ->
              repeat(8) { CircuitContent(Pane) }
              CircuitContent(Broken)
            }
          else -> com.slack.circuit.runtime.ui.ui<State> { _, _ -> }
        }
      }
      .build()

  private fun ComposeUiTest.setNavContent(
    navStack: SaveableNavStack,
    decoration: NavDecoration = NavigatorDefaults.EmptyDecoration,
  ): Navigator {
    val navigator = Navigator(navStack, onRootPop = {})
    setContent {
      CircuitCompositionLocals(circuit) {
        NavigableCircuitContent(navigator = navigator, navStack = navStack, decoration = decoration)
      }
    }
    waitForIdle()
    return navigator
  }

  private fun kinds(): List<Kind> = tracer.snapshot().transitions.map { it.kind }

  private fun shape(): String = tracer.current.value.shape()

  @Test
  fun followsANavigator() = runComposeUiTest {
    val navigator = setNavContent(SaveableNavStack(Home))
    assertEquals("stack s1\n  * Home (Composed)\n", shape())

    navigator.goTo(Inbox)
    waitForIdle()
    navigator.goTo(Thread)
    waitForIdle()
    assertEquals("Home > Inbox > Thread", tracer.current.value.toPathString())
    // EmptyDecoration composes the current record only.
    assertEquals(
      "stack s1\n  - Home (NotComposed)\n  - Inbox (NotComposed)\n  * Thread (Composed)\n",
      shape(),
    )

    navigator.backward()
    waitForIdle()
    navigator.forward()
    waitForIdle()
    navigator.pop()
    waitForIdle()
    navigator.resetRoot(Settings)
    waitForIdle()

    assertEquals(
      listOf(Kind.Initial, Kind.Push, Kind.Push, Kind.Backward, Kind.Forward, Kind.Pop, Kind.Reset),
      kinds(),
    )
    assertEquals("stack s1\n  * Settings (Composed)\n", shape())
    val trace = tracer.snapshot()
    assertEquals(tracer.current.value.dump(), trace.current.dump())
    assertTrue(trace.opening.isEmpty())
    assertTrue(trace.abandoned.isEmpty())
  }

  @Test
  fun callsInOneFrameArriveAsOneChange() = runComposeUiTest {
    val navigator = setNavContent(SaveableNavStack(Home))
    navigator.goTo(Inbox)
    waitForIdle()

    runOnUiThread {
      navigator.pop()
      navigator.goTo(Thread)
    }
    waitForIdle()
    runOnUiThread {
      navigator.goTo(Settings)
      navigator.pop()
    }
    waitForIdle()
    // A pop at the root changes nothing.
    navigator.resetRoot(Home)
    waitForIdle()
    val count = tracer.snapshot().transitions.size
    navigator.pop()
    waitForIdle()

    assertEquals(listOf(Kind.Initial, Kind.Push, Kind.Replace, Kind.Reset), kinds())
    assertEquals(count, tracer.snapshot().transitions.size)
  }

  @Test
  fun aRestoredStackKeepsItsRecordIds() = runComposeUiTest {
    val navigator = setNavContent(SaveableNavStack(Home))
    navigator.goTo(Inbox)
    waitForIdle()
    val before = tracer.current.value.dump()

    navigator.resetRoot(Settings, StateOptions(save = true, restore = true))
    waitForIdle()
    navigator.resetRoot(Home, StateOptions(save = true, restore = true))
    waitForIdle()
    // A reset to the root that is current, with save and restore, changes nothing.
    navigator.resetRoot(Home, StateOptions(save = true, restore = true))
    waitForIdle()

    assertEquals(before, tracer.current.value.dump())
    assertEquals(listOf(Kind.Initial, Kind.Push, Kind.Reset, Kind.Reset), kinds())
  }

  @Test
  fun nestedContentAndNavigationAttachUnderTheirScreen() = runComposeUiTest {
    val navigator = setNavContent(SaveableNavStack(Home))
    navigator.goTo(Dashboard)
    waitForIdle()
    Navigator(innerStack, onRootPop = {}).goTo(Settings)
    waitForIdle()

    assertEquals(
      """
      stack s1
        - Home (NotComposed)
        * Dashboard (Composed)
          content Pane
          stack s2
            - Account (NotComposed)
            * Settings (Composed)
      """
        .trimIndent() + "\n",
      shape(),
    )
    assertEquals("Home > Dashboard [Pane, Account > Settings]", tracer.current.value.toPathString())

    // Everything nested in Dashboard leaves with it.
    navigator.pop()
    waitForIdle()
    assertEquals("stack s1\n  * Home (Composed)\n", shape())
    assertEquals(tracer.current.value.dump(), tracer.snapshot().current.dump())
  }

  @Test
  fun aDecorationThatKeepsEveryRecordComposed() = runComposeUiTest {
    val navigator = setNavContent(SaveableNavStack(Home), decoration = AllRecordsDecoration)
    navigator.goTo(Inbox)
    waitForIdle()
    val events = tracer.snapshot().events.size

    // No content is created or disposed, so only the stack report shows this change.
    navigator.backward()
    waitForIdle()

    assertEquals("stack s1\n  * Home (Composed)\n  - Inbox (Composed)\n", shape())
    assertEquals(Kind.Backward, kinds().last())
    assertEquals(events + 1, tracer.snapshot().events.size)
  }

  @Test
  fun aPoppedRecordIsOutgoingUntilItsExitEnds() = runComposeUiTest {
    val decoration = ExitHoldingDecoration()
    val navigator = setNavContent(SaveableNavStack(Home), decoration)
    navigator.goTo(Inbox)
    waitForIdle()

    navigator.pop()
    waitForIdle()
    assertEquals("stack s1\n  * Home (Composed)\n  ~ Inbox (Composed)\n", shape())
    assertEquals("Home", tracer.current.value.toPathString())

    // A second navigation during the exit.
    navigator.goTo(Thread)
    waitForIdle()
    assertEquals(
      "stack s1\n  - Home (Composed)\n  * Thread (Composed)\n  ~ Inbox (Composed)\n",
      shape(),
    )

    decoration.exiting = false
    waitForIdle()
    assertEquals("stack s1\n  - Home (NotComposed)\n  * Thread (Composed)\n", shape())
    assertEquals(tracer.current.value.dump(), tracer.snapshot().current.dump())
  }

  @Test
  fun aDecorationThatShowsNoRecordStillReportsItsStack() = runComposeUiTest {
    val navigator = setNavContent(SaveableNavStack(Home), decoration = NoContentDecoration)
    navigator.goTo(Inbox)
    waitForIdle()

    assertEquals("stack s1\n  - Home (NotComposed)\n  * Inbox (NotComposed)\n", shape())
  }

  @Test
  fun unavailableContentIsMarked() = runComposeUiTest {
    setNavContent(SaveableNavStack(Unknown))

    assertEquals("stack s1\n  * Unknown (Unavailable)\n", shape())
  }

  @Test
  fun removingTheNavigationRemovesItsStack() = runComposeUiTest {
    var show by mutableStateOf(true)
    val navStack = SaveableNavStack(Home)
    setContent {
      CircuitCompositionLocals(circuit) {
        if (show) {
          NavigableCircuitContent(
            navigator = Navigator(navStack, onRootPop = {}),
            navStack = navStack,
            decoration = NavigatorDefaults.EmptyDecoration,
          )
        }
      }
    }
    waitForIdle()

    show = false
    waitForIdle()

    assertEquals("", tracer.current.value.dump())
    assertEquals(tracer.current.value.dump(), tracer.snapshot().current.dump())
  }

  @Test
  fun aScreenThatThrowsInItsFirstCompositionIsNamed() {
    var trace: RouteTrace? = null
    val failure = runCatching {
      runComposeUiTest {
        val navigator = setNavContent(SaveableNavStack(Home))
        try {
          navigator.goTo(Broken)
          waitForIdle()
        } finally {
          trace = tracer.snapshot()
        }
      }
    }

    assertTrue(failure.isFailure, "the presenter error reaches the test")
    val captured = checkNotNull(trace)
    val opening = captured.opening.map { it.name }
    val abandoned = captured.abandoned.map { it.screen.name }
    println("Broken: opening=$opening abandoned=$abandoned")
    assertTrue("Broken" in opening + abandoned, "opening=$opening abandoned=$abandoned")
    // The stack report of the failed composition never ran, so the route still ends at Home.
    assertEquals("Home", captured.current.toPathString())
    assertTrue("Broken" in captured.export(TextRouteExporter()))
  }

  @Test
  fun aNestedScreenThatThrowsAfterManySiblingsIsTheLastAbandoned() {
    val failure = runCatching {
      runComposeUiTest { setNavContent(SaveableNavStack(Crowded)) }
    }

    assertTrue(failure.isFailure, "the presenter error reaches the test")
    assertEquals(
      listOf("Crowded", "Pane", "Pane", "Broken"),
      tracer.snapshot().abandoned.map { it.screen.name },
    )
  }

  @Test
  fun aRebuiltCircuitKeepsTheTree() = assertARebuiltCircuitKeepsTheTree { circuit.newBuilder() }

  /** Each build wraps the factories in another object, so foundation sees another observer. */
  @Test
  fun aRebuiltCircuitWithSeveralListenersKeepsTheTree() = assertARebuiltCircuitKeepsTheTree {
    circuit.newBuilder().addEventListenerFactory { _, _ -> object : EventListener {} }
  }

  private fun assertARebuiltCircuitKeepsTheTree(builder: () -> Circuit.Builder) = runComposeUiTest {
    val navStack = SaveableNavStack(Home).apply { push(Dashboard) }
    val navigator = Navigator(navStack, onRootPop = {})
    var current by mutableStateOf(builder().build())
    setContent {
      CircuitCompositionLocals(current) {
        NavigableCircuitContent(
          navigator = navigator,
          navStack = navStack,
          decoration = NavigatorDefaults.EmptyDecoration,
        )
      }
    }
    waitForIdle()
    // Nested content is attached again, so the order of siblings can change.
    val before = shape().lines().sorted()

    current = builder().build()
    waitForIdle()
    assertEquals(before, shape().lines().sorted())
  }

  @Test
  fun contentWithAGivenPresenterAndUiIsPartOfTheHierarchy() = runComposeUiTest {
    setContent {
      CircuitCompositionLocals(circuit) {
        CircuitContent(
          Home,
          presenterOf { State },
          com.slack.circuit.runtime.ui.ui<State> { _, _ -> CircuitContent(Pane) },
        )
      }
    }
    waitForIdle()

    assertEquals("content Home\n  content Pane\n", shape())
  }

  @Test
  fun presentersThatAPresenterRunsAreNestedInItsScreen() = runComposeUiTest {
    var shown by mutableStateOf(true)
    val parent = presenterOf {
      val byCircuit = remember { circuit.presenter(Pane, Navigator.NoOp)!! }
      val injected = remember { presenterOf { State }.traced("Injected") }
      if (shown) {
        byCircuit.present()
        injected.present()
      }
      State
    }
    setContent {
      CircuitCompositionLocals(circuit) {
        CircuitContent(Home, parent, com.slack.circuit.runtime.ui.ui<State> { _, _ -> })
      }
    }
    waitForIdle()
    assertEquals("content Home\n  content Pane\n  content Injected\n", shape())

    shown = false
    waitForIdle()
    assertEquals("content Home\n", shape())
  }

  @Test
  fun contentThatIsNotIncludedAddsNothingToTheHistory() {
    val everything = routeWithSkippedContent(RouteTracer())
    assertEquals("Home [Skipped presenter, Kept presenter, Skipped [Pane]]", everything.path())
    assertEquals(listOf("show Skipped", "close Skipped"), everything.marks())

    val filtered =
      routeWithSkippedContent(
        RouteTracer(includeContent = { it !is Skipped && it != "Skipped presenter" })
      )
    // The screen inside the skipped content is nested in what contains that content.
    assertEquals("Home [Kept presenter, Pane]", filtered.path())
    assertEquals(emptyList(), filtered.marks())
    assertEquals(3, filtered.events.size)
  }

  @Test
  fun contentIsLeftOutWhenIncludeContentThrows() {
    val trace = routeWithSkippedContent(RouteTracer(includeContent = { error("failed") }))
    assertEquals("Home [Pane]", trace.path())
    assertEquals(emptyList(), trace.marks())
  }

  /** Content without a screen, such as an overlay or a SubCircuit. */
  private class Skipped

  /**
   * Shows [Skipped] content with [Pane] in it, next to two traced presenters, in the content of
   * [Home]. Also runs a show call that returns at once.
   */
  private fun routeWithSkippedContent(tracer: RouteTracer): RouteTrace {
    val circuit = circuit.newBuilder().addRouteTracer(tracer).build()
    val source = Skipped()
    val parent = presenterOf {
      remember { presenterOf { State }.traced("Skipped presenter") }.present()
      remember { presenterOf { State }.traced("Kept presenter") }.present()
      State
    }
    var result: String? = null
    lateinit var trace: RouteTrace
    runComposeUiTest {
      setContent {
        CircuitCompositionLocals(circuit) {
          CircuitContent(
            Home,
            parent,
            com.slack.circuit.runtime.ui.ui<State> { _, _ ->
              InstrumentedContent(source) { CircuitContent(Pane) }
            },
          )
          LaunchedEffect(Unit) { result = circuit.instrumentedShow(source) { "shown" } }
        }
      }
      waitForIdle()
      trace = tracer.snapshot()
    }
    assertEquals("shown", result)
    return trace
  }

  private fun RouteTrace.path(): String = current.toPathString()

  private fun RouteTrace.marks(): List<String> =
    events.filterIsInstance<RouteEvent.Mark>().map { it.name }

  @Test
  fun aPresenterThatThrowsInsideAnotherIsTheLastAbandoned() {
    val broken = presenterOf<State> { error("present failed") }.traced("Broken child")
    assertFailsWith<IllegalStateException> {
      runComposeUiTest {
        setContent {
          CircuitCompositionLocals(circuit) {
            CircuitContent(
              Home,
              presenterOf { broken.present() },
              com.slack.circuit.runtime.ui.ui<State> { _, _ -> },
            )
          }
        }
      }
    }
    val trace = tracer.snapshot()
    val unfinished = trace.opening.map { it.name } + trace.abandoned.map { it.screen.name }
    assertEquals(listOf("Home", "Broken child"), unfinished)
  }

  @Test
  fun addRouteTracerKeepsOtherListenerFactories() = runComposeUiTest {
    val screens = mutableListOf<Screen>()
    val withOther =
      circuit
        .newBuilder()
        .addEventListenerFactory { screen, _ ->
          screens += screen
          EventListener.NONE
        }
        .build()
    val navStack = SaveableNavStack(Home)
    setContent {
      CircuitCompositionLocals(withOther) {
        NavigableCircuitContent(
          navigator = Navigator(navStack, onRootPop = {}),
          navStack = navStack,
          decoration = NavigatorDefaults.EmptyDecoration,
        )
      }
    }
    waitForIdle()

    assertEquals(listOf<Screen>(Home), screens)
    assertEquals("stack s1\n  * Home (Composed)\n", shape())
  }

  /** Composes every record of the stack, as a pager or a multi-pane layout does. */
  private object AllRecordsDecoration : NavDecoration {
    @Composable
    override fun <T : NavArgument> DecoratedContent(
      args: NavStackList<T>,
      navigator: Navigator,
      modifier: Modifier,
      content: @Composable (T) -> Unit,
    ) {
      Box(modifier) { args.toList().asReversed().forEach { arg -> key(arg.key) { content(arg) } } }
    }
  }

  /** Keeps each record that was current composed while [exiting], as an exit animation does. */
  private class ExitHoldingDecoration : NavDecoration {
    var exiting by mutableStateOf(true)

    @Composable
    override fun <T : NavArgument> DecoratedContent(
      args: NavStackList<T>,
      navigator: Navigator,
      modifier: Modifier,
      content: @Composable (T) -> Unit,
    ) {
      val shown = remember { mutableListOf<T>() }
      shown.removeAll { it.key == args.active.key }
      if (!exiting) {
        shown.clear()
      }
      shown += args.active
      Box(modifier) { shown.toList().forEach { arg -> key(arg.key) { content(arg) } } }
    }
  }

  /** Shows nothing, so no record content is ever composed. */
  private object NoContentDecoration : NavDecoration {
    @Composable
    override fun <T : NavArgument> DecoratedContent(
      args: NavStackList<T>,
      navigator: Navigator,
      modifier: Modifier,
      content: @Composable (T) -> Unit,
    ) {}
  }
}
