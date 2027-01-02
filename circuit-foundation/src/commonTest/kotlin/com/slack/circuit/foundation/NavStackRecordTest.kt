// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.slack.circuit.foundation.navstack.SaveableNavStack
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.Navigator.StateOptions
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.screen.Screen
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

@OptIn(ExperimentalTestApi::class, InternalCircuitApi::class)
@RunWith(ComposeUiTestRunner::class)
class NavStackRecordTest {

  @Test
  fun navigableContentProvidesItsRecord() = runComposeUiTest {
    val factory = RecordingContextFactory()
    val circuit = testCircuit(factory)
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    val initialRecord = checkNotNull(navStack.currentRecord)

    setContent {
      CircuitCompositionLocals(circuit) {
        NavigableCircuitContent(
          navigator = navigator,
          navStack = navStack,
          decoration = NavigatorDefaults.EmptyDecoration,
        )
      }
    }
    waitForIdle()

    assertSame(initialRecord, factory.lastRecordFor(TestScreen))

    navigator.goTo(TestScreen2)
    waitForIdle()

    val secondRecord = checkNotNull(navStack.currentRecord)
    assertNotSame(initialRecord, secondRecord)
    assertSame(secondRecord, factory.lastRecordFor(TestScreen2))

    // A restored record keeps its identity, so its recreated content reports the same record.
    navigator.resetRoot(TestScreen3, StateOptions(save = true))
    waitForIdle()
    navigator.resetRoot(TestScreen, StateOptions(restore = true))
    waitForIdle()

    assertSame(secondRecord, factory.lastRecordFor(TestScreen2))
  }

  @Test
  fun standaloneContentHasNoRecord() = runComposeUiTest {
    val factory = RecordingContextFactory()
    val circuit = testCircuit(factory)

    setContent { CircuitCompositionLocals(circuit) { CircuitContent(TestScreen) } }
    waitForIdle()

    assertNull(factory.contexts.single().second.navStackRecord)
  }

  private fun testCircuit(factory: EventListener.Factory): Circuit =
    Circuit.Builder()
      .eventListenerFactory(factory)
      .addStaticUi<TestScreen, CircuitUiState> { _, _ -> }
      .addStaticUi<TestScreen2, CircuitUiState> { _, _ -> }
      .addStaticUi<TestScreen3, CircuitUiState> { _, _ -> }
      .build()

  private class RecordingContextFactory : EventListener.Factory {
    val contexts = mutableListOf<Pair<Screen, CircuitContext>>()

    override fun create(screen: Screen, context: CircuitContext): EventListener {
      contexts += screen to context
      return EventListener.NONE
    }

    fun lastRecordFor(screen: Screen): NavStack.Record =
      checkNotNull(contexts.last { it.first == screen }.second.navStackRecord)
  }
}
