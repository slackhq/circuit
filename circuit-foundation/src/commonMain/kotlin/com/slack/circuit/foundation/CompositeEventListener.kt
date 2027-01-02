// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.Ui

/**
 * Returns a factory that creates the listeners of this factory and then those of [added].
 *
 * A factory that is already present, by identity, is not added again. If nothing is added, this
 * returns the receiver, so a caller can compare instances to see whether anything changed.
 */
internal fun EventListener.Factory.plus(added: EventListener.Factory): EventListener.Factory {
  val current = flatten()
  val new = added.flatten().filter { candidate -> current.none { it === candidate } }
  return if (new.isEmpty()) {
    this
  } else {
    CompositeEventListenerFactory(current + new)
  }
}

internal fun EventListener.Factory.flatten(): List<EventListener.Factory> {
  return if (this is CompositeEventListenerFactory) {
    factories
  } else {
    listOf(this)
  }
}

/** Returns this factory if it follows the work that a [CircuitInstrumentation] follows. */
@OptIn(InternalCircuitApi::class)
internal fun EventListener.Factory.asInstrumentation(): CircuitInstrumentation? {
  // A composite always has the type, so check its parts.
  return if (flatten().any { it is CircuitInstrumentation }) {
    this as CircuitInstrumentation
  } else {
    null
  }
}

/**
 * Creates one listener from each of [factories], in order, and sends every event to all of them.
 *
 * [factories] has at least two entries and no entry is a [CompositeEventListenerFactory].
 */
@OptIn(InternalCircuitApi::class)
internal class CompositeEventListenerFactory(val factories: List<EventListener.Factory>) :
  EventListener.Factory, NavStackObserver, CircuitInstrumentation {

  /** The factories that also observe navigation state, in the order they were added. */
  private val observers = factories.filterIsInstance<NavStackObserver>()

  /** The factories that also follow work outside [CircuitContent], in the order they were added. */
  private val instrumentations = factories.filterIsInstance<CircuitInstrumentation>()

  override fun onNavStackChanged(
    host: NavStackHost,
    parent: CircuitContext?,
    navStack: NavStackList<out NavStack.Record>?,
  ) {
    for (observer in observers) {
      observer.onNavStackChanged(host, parent, navStack)
    }
  }

  override fun onNavStackDisposed(host: NavStackHost) {
    for (observer in observers.asReversed()) {
      observer.onNavStackDisposed(host)
    }
  }

  override fun create(screen: Screen, context: CircuitContext): EventListener = factories.combine {
    it.create(screen, context)
  }

  override fun createForContent(source: Any, context: CircuitContext): EventListener =
    instrumentations.combine {
      it.createForContent(source, context)
    }

  override fun createForPresenter(source: Any, parent: CircuitContext?): EventListener =
    instrumentations.combine {
      it.createForPresenter(source, parent)
    }

  override suspend fun <Result> traceShow(source: Any, show: suspend () -> Result): Result {
    // The first factory brackets the others, as the first listener does.
    val traced =
      instrumentations.foldRight(show) { instrumentation, next ->
        { instrumentation.traceShow(source, next) }
      }
    return traced()
  }

  private inline fun <T> List<T>.combine(create: (T) -> EventListener): EventListener {
    // A factory returns NONE to opt out, so those listeners need no calls.
    val listeners = map(create).filter { it !== EventListener.NONE }
    return when (listeners.size) {
      0 -> EventListener.NONE
      1 -> listeners[0]
      else -> CompositeEventListener(listeners)
    }
  }
}

/**
 * Sends every event to each of [listeners].
 *
 * Events that start work go to the listeners in order. Events that end work go in reverse order.
 * The first listener then brackets the others: its `onBefore` callbacks run first and its `onAfter`
 * callbacks run last.
 *
 * This class must override every [EventListener] function. A function it does not override keeps
 * its no-op default, and the listeners would never receive that event.
 */
internal class CompositeEventListener(private val listeners: List<EventListener>) : EventListener {

  private inline fun inOrder(block: (EventListener) -> Unit) {
    for (index in listeners.indices) {
      block(listeners[index])
    }
  }

  private inline fun inReverse(block: (EventListener) -> Unit) {
    for (index in listeners.indices.reversed()) {
      block(listeners[index])
    }
  }

  override fun start() = inOrder { it.start() }

  @OptIn(InternalCircuitApi::class)
  override fun onEnterComposition() = inOrder { it.onEnterComposition() }

  override fun onBeforeCreatePresenter(
    screen: Screen,
    navigator: Navigator,
    context: CircuitContext,
  ) = inOrder { it.onBeforeCreatePresenter(screen, navigator, context) }

  override fun onAfterCreatePresenter(
    screen: Screen,
    navigator: Navigator,
    presenter: Presenter<*>?,
    context: CircuitContext,
  ) = inReverse { it.onAfterCreatePresenter(screen, navigator, presenter, context) }

  override fun onBeforeCreateUi(screen: Screen, context: CircuitContext) = inOrder {
    it.onBeforeCreateUi(screen, context)
  }

  override fun onAfterCreateUi(screen: Screen, ui: Ui<*>?, context: CircuitContext) = inReverse {
    it.onAfterCreateUi(screen, ui, context)
  }

  override fun onUnavailableContent(
    screen: Screen,
    presenter: Presenter<*>?,
    ui: Ui<*>?,
    context: CircuitContext,
  ) = inOrder { it.onUnavailableContent(screen, presenter, ui, context) }

  override fun onState(state: CircuitUiState) = inOrder { it.onState(state) }

  override fun onBeforePresent() = inOrder { it.onBeforePresent() }

  override fun onAfterPresent() = inReverse { it.onAfterPresent() }

  override fun onBeforeContent() = inOrder { it.onBeforeContent() }

  override fun onAfterContent() = inReverse { it.onAfterContent() }

  override fun onStartPresent() = inOrder { it.onStartPresent() }

  override fun onDisposePresent() = inReverse { it.onDisposePresent() }

  override fun onStartContent() = inOrder { it.onStartContent() }

  override fun onDisposeContent() = inReverse { it.onDisposeContent() }

  override fun dispose() = inReverse { it.dispose() }
}
