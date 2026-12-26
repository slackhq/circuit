// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.tracing

import com.google.common.truth.Truth.assertThat
import com.slack.circuit.foundation.Navigator
import com.slack.circuit.foundation.navstack.SaveableNavStack
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.Navigator.StateOptions
import com.slack.circuit.runtime.navigation.NavStack
import kotlin.test.Test

class TracingNavStackTest {

  @Test
  fun pushAndPopRecordSectionsNamedForTheScreen() = traceTest { fixture ->
    val navStack = tracedNavStack(fixture)

    assertThat(navStack.push(DetailScreen(1))).isTrue()
    assertThat(navStack.pop()?.screen).isEqualTo(DetailScreen(1))

    val events = fixture.events()
    assertThat(events.paths())
      .containsExactly("Circuit.push DetailScreen", "Circuit.pop DetailScreen")
    assertThat(events.sections("Circuit.push DetailScreen").single().metadata)
      .containsExactly("from", "HomeScreen")
    assertThat(events.sections("Circuit.pop DetailScreen").single().metadata)
      .containsExactly("from", "DetailScreen")
    assertThat(events.filter { it.type == TRACE_EVENT_BEGIN }.map { it.category }.distinct())
      .containsExactly(CircuitTracing.NAVIGATION_CATEGORY)
  }

  @Test
  fun forwardAndBackwardRecordSections() = traceTest { fixture ->
    val navStack = tracedNavStack(fixture)
    navStack.push(DetailScreen(1))
    fixture.clear()

    assertThat(navStack.backward()).isTrue()
    assertThat(navStack.forward()).isTrue()

    assertThat(fixture.events().paths()).containsExactly("Circuit.backward", "Circuit.forward")
  }

  @Test
  fun popUntilRecordsEachPop() = traceTest { fixture ->
    val navStack = tracedNavStack(fixture)
    navStack.push(DetailScreen(1))
    navStack.push(DetailScreen(2))
    fixture.clear()

    val popped = navStack.popUntil { it.screen == HomeScreen }

    assertThat(popped.map { it.screen }).containsExactly(DetailScreen(2), DetailScreen(1)).inOrder()
    assertThat(fixture.events().sections("Circuit.pop DetailScreen")).hasSize(2)
  }

  @Test
  fun navigatorResetRootRecordsItsPopsAndPush() = traceTest { fixture ->
    val navStack = tracedNavStack(fixture)
    val navigator = Navigator(navStack, onRootPop = {})
    navigator.goTo(DetailScreen(1))
    fixture.clear()

    navigator.resetRoot(DetailScreen(2))

    assertThat(fixture.events().paths())
      .containsExactly(
        "Circuit.pop DetailScreen",
        "Circuit.pop HomeScreen",
        "Circuit.push DetailScreen",
      )
      .inOrder()
    assertThat(navStack.currentRecord?.screen).isEqualTo(DetailScreen(2))
  }

  @Test
  fun restoringARootRecordsRestoreState() = traceTest { fixture ->
    val navStack = tracedNavStack(fixture)
    val navigator = Navigator(navStack, onRootPop = {})
    navigator.resetRoot(DetailScreen(1), StateOptions.SaveAndRestore)
    fixture.clear()

    navigator.resetRoot(HomeScreen, StateOptions.SaveAndRestore)

    assertThat(fixture.events().paths())
      .containsExactly("Circuit.pop DetailScreen", "Circuit.restoreState HomeScreen")
      .inOrder()
  }

  @Test
  fun disabledCategoryStillNavigates() {
    TraceDriverFixture(isCategoryEnabled = { it != CircuitTracing.NAVIGATION_CATEGORY }).use {
      fixture ->
      val navStack = tracedNavStack(fixture)

      assertThat(navStack.push(DetailScreen(1))).isTrue()

      assertThat(navStack.currentRecord?.screen).isEqualTo(DetailScreen(1))
      assertThat(fixture.events()).isEmpty()
    }
  }

  @Test
  fun readsComeFromTheWrappedStack() = traceTest { fixture ->
    val delegate = SaveableNavStack(HomeScreen)
    val navStack = delegate.traced(CircuitTracing(tracer = { fixture.tracer }))

    navStack.push(DetailScreen(1))

    assertThat(navStack.size).isEqualTo(2)
    assertThat(navStack.currentRecord).isSameInstanceAs(delegate.currentRecord)
    assertThat(navStack.snapshot()).isEqualTo(delegate.snapshot())
  }

  @Test
  fun tracingTheSameStackTwiceDoesNotWrapTwice() = traceTest { fixture ->
    val tracing = CircuitTracing(tracer = { fixture.tracer })
    val delegate = SaveableNavStack(HomeScreen)
    val navStack = delegate.traced(tracing)

    assertThat(navStack.traced(tracing)).isSameInstanceAs(navStack)
    assertThat(delegate.traced(tracing)).isEqualTo(navStack)

    navStack.traced(tracing).push(DetailScreen(1))
    assertThat(fixture.events().sections("Circuit.push DetailScreen")).hasSize(1)
  }

  private fun tracedNavStack(fixture: TraceDriverFixture): NavStack<SaveableNavStack.Record> =
    SaveableNavStack(HomeScreen).traced(CircuitTracing(tracer = { fixture.tracer }))
}
