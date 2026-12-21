// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import com.google.common.truth.Truth.assertThat
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.Ui
import java.lang.reflect.Modifier
import org.junit.Test

class AddEventListenerFactoryTest {

  private val log = mutableListOf<String>()
  private val context = CircuitContext.EMPTY

  private fun factory(name: String) = EventListener.Factory { _, _ -> LoggingEventListener(name) }

  @Test
  fun firstFactoryIsSetWithoutAWrapper() {
    val a = factory("a")

    val builder = Circuit.Builder().addEventListenerFactory(a)

    assertThat(builder.eventListenerFactory).isSameInstanceAs(a)
  }

  @Test
  fun eventsThatStartWorkRunInOrderAndEventsThatEndWorkRunInReverse() {
    val listener =
      Circuit.Builder()
        .addEventListenerFactory(factory("a"))
        .addEventListenerFactory(factory("b"))
        .eventListenerFactory!!
        .create(TestScreen, context)

    listener.start()
    listener.onBeforeCreatePresenter(TestScreen, Navigator.NoOp, context)
    listener.onAfterCreatePresenter(TestScreen, Navigator.NoOp, null, context)
    listener.onBeforeCreateUi(TestScreen, context)
    listener.onAfterCreateUi(TestScreen, null, context)
    listener.onUnavailableContent(TestScreen, null, null, context)
    listener.onStartPresent()
    listener.onBeforePresent()
    listener.onAfterPresent()
    listener.onState(TestState)
    listener.onStartContent()
    listener.onBeforeContent()
    listener.onAfterContent()
    listener.onDisposeContent()
    listener.onDisposePresent()
    listener.dispose()

    assertThat(log)
      .containsExactly(
        "a.start",
        "b.start",
        "a.onBeforeCreatePresenter",
        "b.onBeforeCreatePresenter",
        "b.onAfterCreatePresenter",
        "a.onAfterCreatePresenter",
        "a.onBeforeCreateUi",
        "b.onBeforeCreateUi",
        "b.onAfterCreateUi",
        "a.onAfterCreateUi",
        "a.onUnavailableContent",
        "b.onUnavailableContent",
        "a.onStartPresent",
        "b.onStartPresent",
        "a.onBeforePresent",
        "b.onBeforePresent",
        "b.onAfterPresent",
        "a.onAfterPresent",
        "a.onState",
        "b.onState",
        "a.onStartContent",
        "b.onStartContent",
        "a.onBeforeContent",
        "b.onBeforeContent",
        "b.onAfterContent",
        "a.onAfterContent",
        "b.onDisposeContent",
        "a.onDisposeContent",
        "b.onDisposePresent",
        "a.onDisposePresent",
        "b.dispose",
        "a.dispose",
      )
      .inOrder()
  }

  @Test
  fun aFactoryThatIsAlreadyPresentIsNotAddedAgain() {
    val a = factory("a")
    val b = factory("b")
    val builder = Circuit.Builder().addEventListenerFactory(a).addEventListenerFactory(b)
    val composite = builder.eventListenerFactory

    builder.addEventListenerFactory(a).addEventListenerFactory(b)

    assertThat(builder.eventListenerFactory).isSameInstanceAs(composite)
  }

  @Test
  fun aBuilderFromACircuitKeepsItsFactories() {
    val a = factory("a")
    val b = factory("b")
    val circuit = Circuit.Builder().addEventListenerFactory(a).addEventListenerFactory(b).build()

    val builder =
      circuit.newBuilder().addEventListenerFactory(b).addEventListenerFactory(factory("c"))
    builder.eventListenerFactory!!.create(TestScreen, context).start()

    assertThat(log).containsExactly("a.start", "b.start", "c.start").inOrder()
  }

  @Test
  fun addingACompositeAddsOnlyItsNewFactories() {
    val a = factory("a")
    val first = Circuit.Builder().addEventListenerFactory(a).addEventListenerFactory(factory("b"))
    val second = Circuit.Builder().addEventListenerFactory(a)

    second.addEventListenerFactory(first.eventListenerFactory!!)
    second.eventListenerFactory!!.create(TestScreen, context).start()

    assertThat(log).containsExactly("a.start", "b.start").inOrder()
  }

  @Test
  fun eventListenerFactoryReplacesTheAddedFactories() {
    val c = factory("c")

    val builder =
      Circuit.Builder()
        .addEventListenerFactory(factory("a"))
        .addEventListenerFactory(factory("b"))
        .eventListenerFactory(c)

    assertThat(builder.eventListenerFactory).isSameInstanceAs(c)
  }

  @Test
  fun aFactoryThatReturnsNoneGetsNoListener() {
    val a = factory("a")
    val none = EventListener.Factory { _, _ -> EventListener.NONE }
    val factory =
      Circuit.Builder()
        .addEventListenerFactory(none)
        .addEventListenerFactory(a)
        .eventListenerFactory!!

    val listener = factory.create(TestScreen, context)

    assertThat(listener).isInstanceOf(LoggingEventListener::class.java)
    val allNone =
      Circuit.Builder().addEventListenerFactory(none).addEventListenerFactory { _, _ ->
        EventListener.NONE
      }
    assertThat(allNone.eventListenerFactory!!.create(TestScreen, context))
      .isSameInstanceAs(EventListener.NONE)
  }

  /**
   * A function that the composite does not override keeps the no-op default of [EventListener], and
   * the added listeners would never receive that event.
   */
  @Test
  fun compositeOverridesEveryEventListenerFunction() {
    fun Class<*>.instanceFunctions() =
      declaredMethods
        .filter {
          !it.isSynthetic && !Modifier.isStatic(it.modifiers) && !Modifier.isPrivate(it.modifiers)
        }
        .map { it.name }
        .toSet()

    assertThat(CompositeEventListener::class.java.instanceFunctions())
      .containsAtLeastElementsIn(EventListener::class.java.instanceFunctions())
  }

  private inner class LoggingEventListener(private val name: String) : EventListener {
    private fun log(event: String) {
      log += "$name.$event"
    }

    override fun start() = log("start")

    override fun onBeforeCreatePresenter(
      screen: Screen,
      navigator: Navigator,
      context: CircuitContext,
    ) = log("onBeforeCreatePresenter")

    override fun onAfterCreatePresenter(
      screen: Screen,
      navigator: Navigator,
      presenter: Presenter<*>?,
      context: CircuitContext,
    ) = log("onAfterCreatePresenter")

    override fun onBeforeCreateUi(screen: Screen, context: CircuitContext) = log("onBeforeCreateUi")

    override fun onAfterCreateUi(screen: Screen, ui: Ui<*>?, context: CircuitContext) =
      log("onAfterCreateUi")

    override fun onUnavailableContent(
      screen: Screen,
      presenter: Presenter<*>?,
      ui: Ui<*>?,
      context: CircuitContext,
    ) = log("onUnavailableContent")

    override fun onState(state: CircuitUiState) = log("onState")

    override fun onBeforePresent() = log("onBeforePresent")

    override fun onAfterPresent() = log("onAfterPresent")

    override fun onBeforeContent() = log("onBeforeContent")

    override fun onAfterContent() = log("onAfterContent")

    override fun onStartPresent() = log("onStartPresent")

    override fun onDisposePresent() = log("onDisposePresent")

    override fun onStartContent() = log("onStartContent")

    override fun onDisposeContent() = log("onDisposeContent")

    override fun dispose() = log("dispose")
  }

  private data object TestState : CircuitUiState
}
