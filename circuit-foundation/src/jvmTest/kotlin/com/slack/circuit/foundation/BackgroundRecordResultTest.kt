// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.slack.circuit.foundation.navstack.rememberSaveableNavStack
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.GoToNavigator
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.presenter.presenterOf
import com.slack.circuit.runtime.rememberAnsweringNavigator as rememberRuntimeAnsweringNavigator
import com.slack.circuit.runtime.screen.CircuitSaver
import com.slack.circuit.runtime.screen.PopResult
import com.slack.circuit.runtime.screen.Screen
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCircuitApi::class)
@RunWith(ComposeUiTestRunner::class)
class BackgroundRecordResultTest {
  @get:Rule val composeTestRule = createComposeRule()

  private val root = PaneScreen("root")
  private val detail = PaneScreen("detail")
  private val states = mutableMapOf<PaneScreen, PaneState>()
  private lateinit var navigator: Navigator

  @Test
  fun recordFirstComposedInBackgroundReceivesItsOwnResultWhenActive() {
    setPaneContent(root, detail)
    composeTestRule.runOnIdle {
      assertEquals(setOf(root, detail), states.keys)
      navigator.pop()
    }
    composeTestRule.runOnIdle { states.getValue(root).pick() }
    composeTestRule.runOnIdle { navigator.pop(PaneResult(42)) }
    composeTestRule.runOnIdle { assertEquals(42, states.getValue(root).result) }
  }

  @Test
  fun visibleRecordReceivesResultRequestedWhileAnotherRecordIsCurrent() {
    setPaneContent(root)
    composeTestRule.runOnIdle { navigator.goTo(detail) }
    composeTestRule.runOnIdle { states.getValue(root).pick() }
    composeTestRule.runOnIdle { navigator.pop(PaneResult(42)) }
    composeTestRule.runOnIdle {
      assertEquals(42, states.getValue(root).result)
      assertEquals(null, states.getValue(detail).result)
    }
  }

  @Test
  fun explicitlySuppliedStackDoesNotInheritTheParentRecordIdentity() {
    lateinit var childNavigator: Navigator
    lateinit var childAnswering: GoToNavigator
    var received: Int? = null
    val circuit =
      Circuit.Builder()
        .addPresenter<PaneScreen, PaneState> { screen, _, _ ->
          presenterOf {
            val childStack = rememberSaveableNavStack(PaneScreen("child"))
            val childResults = rememberAnsweringResultHandler()
            val childBase = rememberCircuitNavigator(childStack, onRootPop = {})
            childNavigator = rememberAnsweringResultNavigator(childBase, childStack, childResults)
            childAnswering =
              rememberAnsweringNavigator(childStack, childResults, PaneResult::class) {
                received = it.value
              }
            PaneState(screen, null) {}
          }
        }
        .addUi<PaneScreen, PaneState> { _, _ -> }
        .build()
    composeTestRule.setContent {
      CircuitCompositionLocals(circuit, CircuitSaver.NoOp) {
        val parentStack = rememberSaveableNavStack(PaneScreen("parent"))
        val parentNavigator = rememberCircuitNavigator(parentStack, onRootPop = {})
        NavigableCircuitContent(parentNavigator, parentStack)
      }
    }
    composeTestRule.runOnIdle { childAnswering.goTo(PaneScreen("picker")) }
    composeTestRule.runOnIdle { childNavigator.pop(PaneResult(71)) }
    composeTestRule.runOnIdle { assertEquals(71, received) }
  }

  /** Shows every record of a stack with [screens] at once. The last screen is current. */
  private fun setPaneContent(vararg screens: PaneScreen) {
    val circuit =
      Circuit.Builder()
        .addPresenter<PaneScreen, PaneState> { screen, fallback, _ ->
          presenterOf {
            var result by rememberSaveable { mutableStateOf<Int?>(null) }
            val answering =
              rememberRuntimeAnsweringNavigator<PaneResult>(fallback) { result = it.value }
            PaneState(screen, result) { answering.goTo(PaneScreen("picker")) }
          }
        }
        .addUi<PaneScreen, PaneState> { state, _ -> SideEffect { states[state.screen] = state } }
        .build()
    val decoration =
      object : NavDecoration {
        @Composable
        override fun <T : NavArgument> DecoratedContent(
          args: NavStackList<T>,
          navigator: Navigator,
          modifier: Modifier,
          content: @Composable (T) -> Unit,
        ) {
          for (arg in args) {
            key(arg.key) { ProvideRecordLifecycle(true) { content(arg) } }
          }
        }
      }
    composeTestRule.setContent {
      CircuitCompositionLocals(circuit, CircuitSaver.NoOp) {
        val stack = rememberSaveableNavStack(screens.toList())
        val baseNavigator = rememberCircuitNavigator(stack, onRootPop = {})
        val answeringNavigator = rememberAnsweringResultNavigator(baseNavigator, stack)
        navigator = answeringNavigator
        NavigableCircuitContent(answeringNavigator, decoration = decoration)
      }
    }
  }
}

private data class PaneScreen(val name: String) : Screen

private data class PaneResult(val value: Int) : PopResult

private data class PaneState(
  val screen: PaneScreen,
  val result: Int?,
  val pick: () -> Unit,
) : CircuitUiState
