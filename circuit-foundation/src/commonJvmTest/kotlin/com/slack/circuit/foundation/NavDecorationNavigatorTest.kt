// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.slack.circuit.backstack.SaveableBackStack
import com.slack.circuit.backstack.rememberSaveableBackStack
import com.slack.circuit.internal.test.TestContentTags.TAG_GO_NEXT
import com.slack.circuit.internal.test.TestCountPresenter
import com.slack.circuit.internal.test.TestScreen
import com.slack.circuit.internal.test.createTestCircuit
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.screen.Screen
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(ComposeUiTestRunner::class)
class NavDecorationNavigatorTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun recordContentGetsTheNavigatorTheDecorationPasses() {
    val circuit = createTestCircuit(rememberType = TestCountPresenter.RememberType.Standard)
    val decoration = RecordingDecoration()
    lateinit var backStack: SaveableBackStack
    composeTestRule.setContent {
      CircuitCompositionLocals(circuit) {
        backStack = rememberSaveableBackStack(TestScreen.ScreenA)
        val navigator = rememberCircuitNavigator(backStack, onRootPop = {})
        NavigableCircuitContent(
          navigator = navigator,
          backStack = backStack,
          decoration = decoration,
        )
      }
    }
    val recordA = requireNotNull(backStack.topRecord)

    composeTestRule.onNodeWithTag(TAG_GO_NEXT).performClick()
    composeTestRule.waitForIdle()

    assertEquals(listOf<Pair<String, Screen>>(recordA.key to TestScreen.ScreenB), decoration.goTos)
  }

  private class RecordingDecoration : NavDecoration {
    val goTos = mutableListOf<Pair<String, Screen>>()

    @Composable
    override fun <T : NavArgument> DecoratedContent(
      args: NavStackList<T>,
      navigator: Navigator,
      modifier: Modifier,
      content: @Composable (T) -> Unit,
    ) {
      content(args.active)
    }

    @Composable
    override fun <T : NavArgument> DecoratedContent(
      args: NavStackList<T>,
      navigator: Navigator,
      modifier: Modifier,
      content: @Composable (arg: T, navigator: Navigator) -> Unit,
    ) {
      val record = args.active
      val recording =
        remember(record, navigator) {
          object : Navigator by navigator {
            override fun goTo(screen: Screen): Boolean {
              goTos += record.key to screen
              return navigator.goTo(screen)
            }
          }
        }
      content(record, recording)
    }
  }
}
