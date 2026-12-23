// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing

import androidx.tracing.Tracer
import com.google.common.truth.Truth.assertThat
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.Ui
import kotlin.test.Test

class AddTracingTest {

  @Test
  fun tracingBecomesTheFactoryWhenNoneIsSet() {
    val tracing = CircuitTracing()

    val builder = Circuit.Builder().addTracing(tracing)

    assertThat(builder.eventListenerFactory).isSameInstanceAs(tracing)
  }

  @Test
  fun addingTheSameTracingAgainChangesNothing() {
    val tracing = CircuitTracing()
    val builder = Circuit.Builder().eventListenerFactory { _, _ -> EventListener.NONE }
    val chained = builder.addTracing(tracing).eventListenerFactory

    assertThat(builder.addTracing(tracing).eventListenerFactory).isSameInstanceAs(chained)
  }

  @Test
  fun listenerAddedAfterTracingRunsInsideTheTraceSections() = traceTest { fixture ->
    val later = MarkingEventListener(fixture.tracer)
    val factory =
      Circuit.Builder()
        .addTracing(CircuitTracing(tracer = { fixture.tracer }))
        .addEventListenerFactory { _, _ -> later }
        .eventListenerFactory!!
    val context = CircuitContext.EMPTY

    val listener = factory.create(HomeScreen, context)
    listener.onBeforeCreatePresenter(HomeScreen, Navigator.NoOp, context)
    listener.onAfterCreatePresenter(HomeScreen, Navigator.NoOp, presenter = null, context)
    listener.onBeforeCreateUi(HomeScreen, context)
    listener.onAfterCreateUi(HomeScreen, ui = null, context)
    listener.onBeforePresent()
    listener.onAfterPresent()
    listener.onBeforeContent()
    listener.onAfterContent()

    // The later listener's marks sit between the begin and end of each section.
    assertThat(fixture.events().paths())
      .containsExactly(
        "Circuit.createPresenter HomeScreen",
        "Circuit.createPresenter HomeScreen > before",
        "Circuit.createPresenter HomeScreen > after",
        "Circuit.createUi HomeScreen",
        "Circuit.createUi HomeScreen > before",
        "Circuit.createUi HomeScreen > after",
        "Circuit.present HomeScreen",
        "Circuit.present HomeScreen > before",
        "Circuit.present HomeScreen > after",
        "Circuit.content HomeScreen",
        "Circuit.content HomeScreen > before",
        "Circuit.content HomeScreen > after",
      )
      .inOrder()
  }
}

/** Records an instant for each before and after callback, to show where it runs in the trace. */
private class MarkingEventListener(private val tracer: Tracer) : EventListener {
  override fun onBeforeCreatePresenter(
    screen: Screen,
    navigator: Navigator,
    context: CircuitContext,
  ) = mark("before")

  override fun onAfterCreatePresenter(
    screen: Screen,
    navigator: Navigator,
    presenter: Presenter<*>?,
    context: CircuitContext,
  ) = mark("after")

  override fun onBeforeCreateUi(screen: Screen, context: CircuitContext) = mark("before")

  override fun onAfterCreateUi(screen: Screen, ui: Ui<*>?, context: CircuitContext) = mark("after")

  override fun onBeforePresent() = mark("before")

  override fun onAfterPresent() = mark("after")

  override fun onBeforeContent() = mark("before")

  override fun onAfterContent() = mark("after")

  private fun mark(name: String) {
    tracer.instant(category = "test", name = name)
  }
}
