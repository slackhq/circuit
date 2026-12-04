// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.adaptive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.slack.circuit.backstack.rememberSaveableBackStack
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.NavDecoration
import com.slack.circuit.foundation.NavigableCircuitContent
import com.slack.circuit.foundation.rememberCircuitNavigator
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.navigation.navStackListOf
import com.slack.circuit.runtime.presenter.presenterOf
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.ui
import kotlin.test.Test

/** Tests [rememberPaneNavigation] with its default arguments and with a split width. */
@OptIn(ExperimentalTestApi::class)
class PaneNavigationTest {
  private data object Root : Screen

  private data class Detail(val id: Int) : PaneScreen {
    override val paneStyle: PaneStyle
      get() = PaneStyle.ListDetail
  }

  /** A list that opens over other screens and takes the start pane. */
  private data object Inbox : PaneScreen {
    override val paneStyle: PaneStyle
      get() = PaneStyle.List
  }

  /** A screen with no pane style of its own. */
  private data class Plain(val id: Int) : Screen

  private data class TestState(val screen: Screen) : CircuitUiState

  private val circuit =
    Circuit.Builder()
      .addPresenterFactory { screen, _, _ -> presenterOf { TestState(screen) } }
      .addUiFactory { _, _ -> ui<TestState> { state, _ -> BasicText("${state.screen}") } }
      .build()

  @Test
  fun defaultsShowPanesAndReplaceTheDetail() = runComposeUiTest {
    lateinit var panes: PaneNavigation
    lateinit var navigator: Navigator
    setContent {
      CircuitCompositionLocals(circuit) {
        // Wide enough for two panes
        Box(Modifier.size(1000.dp, 700.dp)) {
          val backStack = rememberSaveableBackStack(Root)
          navigator = rememberCircuitNavigator(backStack) {}
          panes = rememberPaneNavigation(navigator)
          NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
        }
      }
    }

    runOnIdle { panes.navigator.goTo(Detail(1)) }
    onNodeWithText("$Root").assertExists()
    onNodeWithText("${Detail(1)}").assertExists()
    runOnIdle { check(panes.host.isSplit) }

    // The result destructures as the navigator, the decoration, and the host
    runOnIdle {
      val (paneNavigator, decoration, host) = panes
      check(paneNavigator === panes.navigator)
      check(decoration === panes.decoration)
      check(host === panes.host)
    }

    // The navigator has the replace interceptor
    runOnIdle { panes.navigator.goTo(Detail(2)) }
    onNodeWithText("${Detail(2)}").assertExists()
    onAllNodesWithText("${Detail(1)}").assertCountEquals(0)
    runOnIdle { check(navigator.peekBackStack() == listOf(Detail(2), Root)) }
  }

  /**
   * Opens a detail over the root in a decoration of [width] by [height] and returns whether the
   * panes split.
   */
  private fun splits(
    width: Int,
    height: Int,
    minSplitWidth: Dp? = null,
    window: (@Composable (DpSize) -> PaneWindow)? = null,
  ): Boolean {
    var split = false
    runComposeUiTest {
      lateinit var panes: PaneNavigation
      setContent {
        CircuitCompositionLocals(circuit) {
          // Taller than the test window, so the decoration gets the full device height
          Box(Modifier.requiredSize(width.dp, height.dp)) {
            val backStack = rememberSaveableBackStack(Root)
            val navigator = rememberCircuitNavigator(backStack) {}
            val paneHost = remember { PaneHost() }
            panes =
              when {
                minSplitWidth == null -> rememberPaneNavigation(navigator, host = paneHost)
                window == null ->
                  rememberPaneNavigation(navigator, host = paneHost, minSplitWidth = minSplitWidth)
                else ->
                  rememberPaneNavigation(
                    navigator,
                    host = paneHost,
                    minSplitWidth = minSplitWidth,
                    window = window,
                  )
              }
            NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
          }
        }
      }
      runOnIdle { panes.navigator.goTo(Detail(1)) }
      onNodeWithText("${Detail(1)}").assertExists()
      runOnIdle { split = panes.host.isSplit }
    }
    return split
  }

  @Test
  fun minSplitWidthMovesTheSplit() {
    // The threshold itself
    check(!splits(699, 900, minSplitWidth = 700.dp))
    check(splits(700, 900, minSplitWidth = 700.dp))
    // An iPad mini in portrait splits with the override and stays single with the default
    check(splits(744, 1133, minSplitWidth = 700.dp))
    check(!splits(744, 1133))
  }

  @Test
  fun customWindowIgnoresMinSplitWidth() {
    check(!splits(744, 1133, minSplitWidth = 700.dp, window = { rememberPaneWindow(it) }))
  }

  @Test
  fun minSplitWidthKeepsTheDecorationAcrossRecompositions() = runComposeUiTest {
    var tick by mutableStateOf(0)
    var minSplitWidth by mutableStateOf(700.dp)
    val decorations = mutableListOf<NavDecoration>()
    setContent {
      CircuitCompositionLocals(circuit) {
        Box(Modifier.size(744.dp, 1133.dp)) {
          // Reads the tick, so a new tick recomposes this content
          BasicText("tick $tick")
          val backStack = rememberSaveableBackStack(Root)
          val navigator = rememberCircuitNavigator(backStack) {}
          val panes = rememberPaneNavigation(navigator, minSplitWidth = minSplitWidth)
          SideEffect { decorations += panes.decoration }
          NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
        }
      }
    }
    tick++
    onNodeWithText("tick 1").assertExists()
    runOnIdle {
      check(decorations.size > 1)
      check(decorations.all { it === decorations.first() })
    }
    minSplitWidth = 840.dp
    runOnIdle { check(decorations.last() !== decorations.first()) }
  }

  @Test
  fun newStrategyAppliesWithoutAStackChange() = runComposeUiTest {
    val neverSplit =
      object : PaneStrategy {
        override fun scene(window: PaneWindow, stack: NavStackList<out NavArgument>): PaneScene? {
          return null
        }
      }
    var strategy by mutableStateOf<PaneStrategy>(neverSplit)
    lateinit var panes: PaneNavigation
    setContent {
      CircuitCompositionLocals(circuit) {
        Box(Modifier.size(1000.dp, 700.dp)) {
          val backStack = rememberSaveableBackStack(Root)
          val navigator = rememberCircuitNavigator(backStack) {}
          panes = rememberPaneNavigation(navigator, strategy = strategy)
          NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
        }
      }
    }
    runOnIdle { panes.navigator.goTo(Detail(1)) }
    onAllNodesWithText("$Root").assertCountEquals(0)

    strategy = ListDetailPaneStrategy()
    onNodeWithText("$Root").assertExists()
    onNodeWithText("${Detail(1)}").assertExists()
  }

  @Test
  fun navigationInOneFrameUsesTheLayoutOfEachStack() = runComposeUiTest {
    lateinit var panes: PaneNavigation
    lateinit var navigator: Navigator
    setContent {
      CircuitCompositionLocals(circuit) {
        Box(Modifier.size(1000.dp, 700.dp)) {
          val backStack = rememberSaveableBackStack(Root)
          navigator = rememberCircuitNavigator(backStack) {}
          panes = rememberPaneNavigation(navigator)
          NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
        }
      }
    }
    runOnIdle { panes.navigator.goTo(Detail(1)) }

    // No composition runs between these two calls. The inbox takes the start pane, so the second
    // detail opens beside it. The first detail is below the inbox and must stay.
    runOnIdle {
      panes.navigator.goTo(Inbox)
      panes.navigator.goTo(Detail(2))
    }
    runOnIdle { check(navigator.peekBackStack() == listOf(Detail(2), Inbox, Detail(1), Root)) }
  }

  @Test
  fun replacedDetailCrossfades() = runComposeUiTest {
    lateinit var panes: PaneNavigation
    setContent {
      CircuitCompositionLocals(circuit) {
        Box(Modifier.size(1000.dp, 700.dp)) {
          val backStack = rememberSaveableBackStack(Root)
          val navigator = rememberCircuitNavigator(backStack) {}
          panes = rememberPaneNavigation(navigator)
          NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
        }
      }
    }
    runOnIdle { panes.navigator.goTo(Detail(1)) }
    val settled = onNodeWithText("${Detail(1)}").getUnclippedBoundsInRoot()

    // Stop part of the way through the replace, while both screens draw
    mainClock.autoAdvance = false
    runOnUiThread { panes.navigator.goTo(Detail(2)) }
    mainClock.advanceTimeBy(50)
    onNodeWithText("${Detail(1)}").assertExists()
    onNodeWithText("${Detail(2)}").assertExists()

    mainClock.autoAdvance = true
    waitForIdle()
    onAllNodesWithText("${Detail(1)}").assertCountEquals(0)
    val replaced = onNodeWithText("${Detail(2)}").getUnclippedBoundsInRoot()
    check(replaced == settled) { "replaced: $replaced, settled: $settled" }
  }

  private fun arg(id: Int, role: PaneRole): PaneArg<Arg> {
    return PaneArg.Record(Arg(Detail(id)), role)
  }

  /** The change from a pane stack with [from] on top to one with [to] on top. */
  private fun change(from: PaneArg<Arg>, to: PaneArg<Arg>): PaneChange? {
    return paneChange(navStackListOf(activeItem = from), navStackListOf(activeItem = to))
  }

  @Test
  fun firstScreenOfAHiddenPaneOpensThePane() {
    val hidden = PaneArg.Placeholder(shown = false)
    check(change(hidden, arg(1, PaneRole.DetailRoot)) == PaneChange.Open)
  }

  @Test
  fun newBottomScreenOfAVisiblePaneReplaces() {
    val shown = PaneArg.Placeholder(shown = true)
    check(change(shown, arg(1, PaneRole.DetailRoot)) == PaneChange.Replace)
    check(change(arg(1, PaneRole.DetailRoot), arg(2, PaneRole.DetailRoot)) == PaneChange.Replace)
    // A screen stacked over the old detail goes with it
    check(change(arg(1, PaneRole.DetailStacked), arg(2, PaneRole.DetailRoot)) == PaneChange.Replace)
    check(change(arg(1, PaneRole.ExtraRoot), arg(2, PaneRole.ExtraRoot)) == PaneChange.Replace)
  }

  @Test
  fun otherChangesKeepTheTransitionOfTheDelegate() {
    // A push over a detail
    check(change(arg(1, PaneRole.DetailRoot), arg(2, PaneRole.DetailStacked)) == null)
    // A switch from the single layout
    check(change(arg(1, PaneRole.Single), arg(2, PaneRole.DetailRoot)) == null)
    check(change(arg(1, PaneRole.Single), arg(2, PaneRole.Single)) == null)
    // The same screen
    check(change(arg(1, PaneRole.DetailRoot), arg(1, PaneRole.DetailRoot)) == null)
  }

  private data class Arg(override val screen: Screen) : NavArgument {
    override val key: String
      get() = screen.toString()
  }

  @Test
  fun rememberedStrategyFollowsWhatItsLambdaCaptures() = runComposeUiTest {
    var tick by mutableStateOf(0)
    var plainIsDetail by mutableStateOf(false)
    val strategies = mutableListOf<ListDetailPaneStrategy>()
    lateinit var panes: PaneNavigation
    setContent {
      CircuitCompositionLocals(circuit) {
        Box(Modifier.size(1000.dp, 700.dp)) {
          // Reads the tick, so a new tick recomposes this content
          BasicText("tick $tick")
          val backStack = rememberSaveableBackStack(Root)
          val navigator = rememberCircuitNavigator(backStack) {}
          val detail = plainIsDetail
          val strategy = rememberListDetailPaneStrategy { screen ->
            if (detail && screen is Plain) {
              PaneStyle.ListDetail
            } else {
              null
            }
          }
          SideEffect { strategies += strategy }
          panes = rememberPaneNavigation(navigator, strategy = strategy)
          NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
        }
      }
    }
    runOnIdle { panes.navigator.goTo(Plain(1)) }
    onAllNodesWithText("$Root").assertCountEquals(0)

    // A recomposition with the same captured value keeps the strategy
    tick++
    onNodeWithText("tick 1").assertExists()
    runOnIdle {
      check(strategies.size > 1)
      check(strategies.all { it === strategies.first() })
    }

    // A new captured value gives a new strategy, which applies without a stack change
    plainIsDetail = true
    onNodeWithText("$Root").assertExists()
    onNodeWithText("${Plain(1)}").assertExists()
    runOnIdle { check(strategies.last() !== strategies.first()) }
  }
}
