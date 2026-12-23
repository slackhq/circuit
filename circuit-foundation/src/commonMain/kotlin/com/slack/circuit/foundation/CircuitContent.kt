// Copyright (C) 2022 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.Navigator.StateOptions
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.navigation.navStackListOf
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.PopResult
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.Ui

@Composable
public fun CircuitContent(
  screen: Screen,
  modifier: Modifier = Modifier,
  circuit: Circuit = requireNotNull(LocalCircuit.current),
  unavailableContent: (@Composable (screen: Screen, modifier: Modifier) -> Unit) =
    circuit.onUnavailableContent,
  key: Any? = screen,
) {
  CircuitContent(screen, Navigator.NoOp, modifier, circuit, unavailableContent, key)
}

@Composable
public fun CircuitContent(
  screen: Screen,
  modifier: Modifier = Modifier,
  onNavEvent: (event: NavEvent) -> Unit,
  circuit: Circuit = requireNotNull(LocalCircuit.current),
  unavailableContent: (@Composable (screen: Screen, modifier: Modifier) -> Unit) =
    circuit.onUnavailableContent,
  key: Any? = screen,
) {
  val navigator =
    remember(onNavEvent) {
      object : Navigator {
        override fun goTo(screen: Screen): Boolean {
          onNavEvent(NavEvent.GoTo(screen))
          return true
        }

        override fun forward(): Boolean {
          onNavEvent(NavEvent.Forward)
          return true
        }

        override fun backward(): Boolean {
          onNavEvent(NavEvent.Backward)
          return true
        }

        override fun resetRoot(newRoot: Screen, options: StateOptions): List<Screen> {
          onNavEvent(NavEvent.ResetRoot(newRoot, options))
          return emptyList()
        }

        override fun pop(result: PopResult?): Screen? {
          onNavEvent(NavEvent.Pop(result))
          return null
        }

        override fun peek(): Screen = screen

        override fun peekBackStack(): List<Screen> = listOf(screen)

        override fun peekNavStack(): NavStackList<Screen> = navStackListOf(screen)
      }
    }
  CircuitContent(screen, navigator, modifier, circuit, unavailableContent, key)
}

@Composable
public fun CircuitContent(
  screen: Screen,
  navigator: Navigator,
  modifier: Modifier = Modifier,
  circuit: Circuit = requireNotNull(LocalCircuit.current),
  unavailableContent: (@Composable (screen: Screen, modifier: Modifier) -> Unit) =
    circuit.onUnavailableContent,
  key: Any? = screen,
) {
  val context = rememberCircuitContext(circuit, screen, navigator)
  CompositionLocalProvider(LocalCircuitContext provides context) {
    CircuitContent(screen, modifier, navigator, circuit, unavailableContent, context, key)
  }
}

/**
 * Remembers the context for content that is composed here, nested in the context of the content
 * around it. A change of [circuit], of a key, or of the place in the navigation makes a new one.
 */
@OptIn(InternalCircuitApi::class)
@Composable
internal fun rememberCircuitContext(
  circuit: Circuit,
  key1: Any?,
  key2: Any? = null,
): CircuitContext {
  val parent = LocalCircuitContext.current
  val record = LocalNavStackRecord.current
  val navStackHost = LocalNavStackHost.current
  return remember(key1, key2, circuit, parent, record, navStackHost) {
    CircuitContext(parent).also {
      it.circuit = circuit
      it.putTag(record?.let(::NavStackRecordTag))
      it.putTag(navStackHost?.let(::NavStackHostTag))
    }
  }
}

@Composable
internal fun CircuitContent(
  screen: Screen,
  modifier: Modifier,
  navigator: Navigator,
  circuit: Circuit,
  unavailableContent: (@Composable (screen: Screen, modifier: Modifier) -> Unit),
  context: CircuitContext,
  key: Any? = screen,
) {
  val eventListener = rememberEventListener(screen, context, factory = circuit.eventListenerFactory)
  // A DisposableEffect only runs for a composition that is applied. A composition that throws is
  // abandoned, so the listener's disposal follows the remembered value instead. The same value
  // tells the listener when its composition is applied.
  remember(eventListener, screen, context) { EventListenerLifecycle(eventListener) }

  // This content reports its presenter to the listener, so it skips the instrumentation that
  // Circuit.presenter() adds.
  val presenter =
    rememberPresenter(screen, navigator, context, eventListener) { s, n, c ->
      circuit.nextPresenter(null, s, n, c)
    }

  val ui = rememberUi(screen, context, eventListener, circuit::ui)

  if (ui != null && presenter != null) {
    (CircuitContent(screen, presenter, ui, modifier, eventListener, key))
  } else {
    eventListener.onUnavailableContent(screen, presenter, ui, context)
    unavailableContent(screen, modifier)
  }
}

/**
 * Runs [presenter] and [ui] for [screen] without a lookup in a [Circuit].
 *
 * @param eventListener the listener for this content. By default, the event listener factories of
 *   the local [Circuit] create it, as they do for the other `CircuitContent` functions. The caller
 *   starts and disposes a listener that it passes. Pass [EventListener.NONE] to report nothing.
 */
@Composable
public fun <UiState : CircuitUiState> CircuitContent(
  screen: Screen,
  presenter: Presenter<UiState>,
  ui: Ui<UiState>,
  modifier: Modifier = Modifier,
  eventListener: EventListener = rememberLocalEventListener(screen),
  key: Any? = screen,
  presentWithLifecycle: Boolean = LocalCircuit.current?.presentWithLifecycle == true,
) {
  if (eventListener is LocalEventListener) {
    CompositionLocalProvider(LocalCircuitContext provides eventListener.context) {
      // The listener reports the presenter, so a presenter from Circuit.presenter() must not.
      val ownPresenter = presenter.withoutInstrumentation()
      PresentedContent(screen, ownPresenter, ui, modifier, eventListener, key, presentWithLifecycle)
    }
  } else {
    PresentedContent(screen, presenter, ui, modifier, eventListener, key, presentWithLifecycle)
  }
}

/** A listener from the local [Circuit], with the [context] that its content must provide. */
private class LocalEventListener(val context: CircuitContext, delegate: EventListener) :
  EventListener by delegate

/**
 * Remembers a listener for [screen] from the event listener factories of the local [Circuit], and
 * disposes it with this call. Returns [EventListener.NONE] if there is no local [Circuit].
 */
@Composable
private fun rememberLocalEventListener(screen: Screen): EventListener {
  val circuit = LocalCircuit.current ?: return EventListener.NONE
  val context = rememberCircuitContext(circuit, screen)
  val listener = rememberEventListener(screen, context, factory = circuit.eventListenerFactory)
  remember(listener) { EventListenerLifecycle(listener) }
  return remember(context, listener) { LocalEventListener(context, listener) }
}

@Composable
private fun <UiState : CircuitUiState> PresentedContent(
  screen: Screen,
  presenter: Presenter<UiState>,
  ui: Ui<UiState>,
  modifier: Modifier,
  eventListener: EventListener,
  key: Any?,
  presentWithLifecycle: Boolean,
) {
  // While the screen is different, in the eyes of compose its position is _the same_, meaning
  // we need to wrap the ui and presenter in a key() to force recomposition if it changes. A good
  // example case of this is when you have code that calls CircuitContent with a common screen with
  // different inputs (but thus same presenter instance type) and you need this to recompose with
  // a different presenter.
  key(key) {
    // Static UI can be rendered directly, no presenter ever needs to be connected
    if (ui is StaticUi) {
      // TODO anything we want to send to the event listener here for state?
      DisposableEffect(screen) {
        eventListener.onStartContent()
        onDispose(eventListener::onDisposeContent)
      }
      eventListener.onBeforeContent()
      ui.Content(modifier)
      eventListener.onAfterContent()
    } else {
      DisposableEffect(screen) {
        eventListener.onStartPresent()
        onDispose(eventListener::onDisposePresent)
      }

      // The before and after callbacks run in this function's body, so they bracket the presenter
      // and the UI on the composing thread each time this content recomposes.
      eventListener.onBeforePresent()
      val state =
        when {
          presentWithLifecycle && presenter !is NonPausablePresenter<UiState> ->
            presenter.presentWithLifecycle()
          else -> presenter.present()
        }
      eventListener.onAfterPresent()

      // TODO not sure why stateFlow + LaunchedEffect + distinctUntilChanged doesn't work here
      SideEffect { eventListener.onState(state) }
      DisposableEffect(screen) {
        eventListener.onStartContent()
        onDispose(eventListener::onDisposeContent)
      }
      eventListener.onBeforeContent()
      ui.Content(state, modifier)
      eventListener.onAfterContent()
    }
  }
}

/**
 * Remembers a new [EventListener] instance for the given [screen] and [context].
 *
 * @param startOnInit indicates whether to call [EventListener.start] automatically after
 *   instantiation. True by default.
 * @param factory a factory to create the [EventListener].
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
public inline fun rememberEventListener(
  screen: Screen,
  context: CircuitContext = CircuitContext.EMPTY,
  startOnInit: Boolean = true,
  factory: EventListener.Factory? = null,
): EventListener {
  return remember(screen, context) {
    (factory?.create(screen, context) ?: EventListener.NONE).also {
      if (startOnInit) {
        it.start()
      }
    }
  }
}

/**
 * Remembers a new [Presenter] instance for the given [screen], [navigator], [context], and
 * [eventListener].
 *
 * @param factory a factory to create the [Presenter].
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
public inline fun rememberPresenter(
  screen: Screen,
  navigator: Navigator = Navigator.NoOp,
  context: CircuitContext = CircuitContext.EMPTY,
  eventListener: EventListener = EventListener.NONE,
  factory: Presenter.Factory,
): Presenter<CircuitUiState>? =
  remember(eventListener, screen, navigator, context) {
    eventListener.onBeforeCreatePresenter(screen, navigator, context)
    @Suppress("UNCHECKED_CAST")
    (factory.create(screen, navigator, context) as Presenter<CircuitUiState>?).also {
      eventListener.onAfterCreatePresenter(screen, navigator, it, context)
    }
  }

/**
 * Remembers a new [Ui] instance for the given [screen], [context], and [eventListener].
 *
 * @param factory a factory to create the [Ui].
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
public inline fun rememberUi(
  screen: Screen,
  context: CircuitContext = CircuitContext.EMPTY,
  eventListener: EventListener = EventListener.NONE,
  factory: Ui.Factory,
): Ui<CircuitUiState>? =
  remember(eventListener, screen, context) {
    eventListener.onBeforeCreateUi(screen, context)
    @Suppress("UNCHECKED_CAST")
    (factory.create(screen, context) as Ui<CircuitUiState>?).also { ui ->
      eventListener.onAfterCreateUi(screen, ui, context)
    }
  }

/**
 * Tells [listener] when the composition that created it is applied. Disposes [listener] when its
 * content leaves the composition, and when that composition is abandoned before it is applied, such
 * as when a presenter throws.
 */
internal class EventListenerLifecycle(private val listener: EventListener) : RememberObserver {
  @OptIn(InternalCircuitApi::class)
  override fun onRemembered() {
    listener.onEnterComposition()
  }

  override fun onForgotten() {
    listener.dispose()
  }

  override fun onAbandoned() {
    listener.dispose()
  }
}
