// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.presenter.Presenter

/**
 * An [EventListener.Factory] that also follows work that no [CircuitContent] reports.
 *
 * Install it with [Circuit.Builder.addEventListenerFactory], as any other factory. Code that runs
 * the work finds it through [LocalCircuit], so an extension such as an overlay host needs no
 * reference to the tracer that an app uses. Other factories never see this work, because it has no
 * [Screen][com.slack.circuit.runtime.screen.Screen].
 */
@InternalCircuitApi
public interface CircuitInstrumentation : EventListener.Factory {
  /**
   * Returns the listener for content that [InstrumentedContent] runs.
   *
   * @param source the object that the content belongs to, such as an overlay.
   * @param context the context of the content. It has a [parent][CircuitContext.parent] when the
   *   content is nested in other content.
   */
  public fun createForContent(source: Any, context: CircuitContext): EventListener =
    EventListener.NONE

  /**
   * Returns the listener for a presenter that another presenter runs. It receives
   * [EventListener.onBeforePresent], [EventListener.onAfterPresent], [EventListener.onState], and
   * the lifecycle events.
   *
   * @param source the screen of the presenter, or the source that [traced] got.
   * @param parent the context of the content whose presenter runs this one, or null outside
   *   content.
   */
  public fun createForPresenter(source: Any, parent: CircuitContext?): EventListener =
    EventListener.NONE

  /**
   * Runs [show], which shows the content of [source] and suspends until that content is done. Calls
   * [show] once and returns its result. [createForContent] gets the same [source] while [show] is
   * suspended.
   */
  public suspend fun <Result> traceShow(source: Any, show: suspend () -> Result): Result = show()
}

/** The event listener factories that are installed on this [Circuit], in the order of the calls. */
@InternalCircuitApi
public val Circuit.eventListenerFactories: List<EventListener.Factory>
  get() = eventListenerFactory?.flatten().orEmpty()

/**
 * Runs [content] and reports it to the [CircuitInstrumentation] of the local [Circuit] as the
 * content of [source]. [CircuitContent] inside [content] is nested in it.
 *
 * [content] receives the listener and calls its before and after functions around the work that
 * they name. The listener is [EventListener.NONE] when there is no instrumentation.
 */
@InternalCircuitApi
@Composable
public fun InstrumentedContent(source: Any, content: @Composable (EventListener) -> Unit) {
  val circuit = LocalCircuit.current
  val instrumentation = circuit?.instrumentation
  if (instrumentation == null) {
    content(EventListener.NONE)
    return
  }
  val context = rememberCircuitContext(circuit, source)
  val listener =
    rememberInstrumentationListener(instrumentation, source, context) {
      createForContent(source, context)
    }
  CompositionLocalProvider(LocalCircuitContext provides context) { content(listener) }
}

/**
 * Runs [show] through [CircuitInstrumentation.traceShow] of this [Circuit]. Run the content of
 * [source] with [InstrumentedContent].
 */
@InternalCircuitApi
public suspend fun <Result> Circuit.instrumentedShow(
  source: Any,
  show: suspend () -> Result,
): Result {
  val instrumentation = instrumentation
  return if (instrumentation == null) {
    show()
  } else {
    instrumentation.traceShow(source, show)
  }
}

/**
 * Returns a presenter that reports its [Presenter.present] calls to the tracers of the local
 * [Circuit], such as `circuitx-tracing` and `circuitx-route-tracer`.
 *
 * Use it for a presenter that another presenter receives as a dependency and runs:
 * ```kotlin
 * class DashboardPresenter(profile: ProfilePresenter) : Presenter<DashboardState> {
 *   private val profile = profile.traced()
 *
 *   @Composable
 *   override fun present(): DashboardState = DashboardState(profile.present())
 * }
 * ```
 *
 * Presenters that [CircuitContent] runs, and presenters from [Circuit.presenter], are reported
 * without this function.
 *
 * @param source identifies the presenter to the tracers. Pass a string to give it a name. The
 *   default is the presenter, which tracers name by its class.
 */
@ExperimentalCircuitApi
public fun <UiState : CircuitUiState> Presenter<UiState>.traced(
  source: Any = this
): Presenter<UiState> {
  // A presenter reports once, so a new source replaces the old one.
  val delegate = withoutInstrumentation()
  return if (delegate is NonPausablePresenter<UiState>) {
    NonPausableInstrumentedPresenter(delegate, source)
  } else {
    InstrumentedPresenter(delegate, source)
  }
}

/** Returns the presenter that [traced] wrapped, or this presenter if it is not wrapped. */
internal fun <UiState : CircuitUiState> Presenter<UiState>.withoutInstrumentation():
  Presenter<UiState> =
  if (this is InstrumentedPresenter<UiState>) {
    delegate
  } else {
    this
  }

private open class InstrumentedPresenter<UiState : CircuitUiState>(
  val delegate: Presenter<UiState>,
  private val source: Any,
) : Presenter<UiState> {
  @OptIn(InternalCircuitApi::class)
  @Composable
  override fun present(): UiState {
    val parent = LocalCircuitContext.current
    val listener =
      rememberInstrumentationListener(LocalCircuit.current?.instrumentation, source, parent) {
        createForPresenter(source, parent)
      }
    listener.onBeforePresent()
    val state = delegate.present()
    listener.onAfterPresent()
    SideEffect { listener.onState(state) }
    return state
  }
}

/** Keeps the marker of its delegate, because [CircuitContent] checks the type of a presenter. */
private class NonPausableInstrumentedPresenter<UiState : CircuitUiState>(
  delegate: Presenter<UiState>,
  source: Any,
) : InstrumentedPresenter<UiState>(delegate, source), NonPausablePresenter<UiState>

/** Remembers and starts the listener that [create] returns, and disposes it with this call. */
@OptIn(InternalCircuitApi::class)
@Composable
private inline fun rememberInstrumentationListener(
  instrumentation: CircuitInstrumentation?,
  source: Any,
  context: CircuitContext?,
  crossinline create: CircuitInstrumentation.() -> EventListener,
): EventListener {
  val listener =
    remember(instrumentation, source, context) {
      (instrumentation?.create() ?: EventListener.NONE).also { it.start() }
    }
  remember(listener) { EventListenerLifecycle(listener) }
  return listener
}
