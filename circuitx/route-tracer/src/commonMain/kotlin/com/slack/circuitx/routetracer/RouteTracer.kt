// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.routetracer

import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitInstrumentation
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.foundation.NavStackHost
import com.slack.circuit.foundation.NavStackObserver
import com.slack.circuit.foundation.navStackHost
import com.slack.circuit.foundation.navStackRecord
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.Ui
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Follows the route of an app at run time: the state of every `NavigableCircuitContent`, the
 * screens that compose inside each record, and a bounded history of changes.
 *
 * Install it with [addRouteTracer]. No call to a `Navigator`, a `NavStack`, or
 * `NavigableCircuitContent` changes.
 *
 * ```kotlin
 * val tracer = RouteTracer()
 * val circuit = Circuit.Builder().addRouteTracer(tracer).build()
 *
 * // In a crash handler.
 * report.attach("route", tracer.snapshot().export(TextRouteExporter()))
 * ```
 *
 * The tracer records a label for each screen and nothing else of it. See [RouteScreenPolicy].
 *
 * The tracer follows state, not calls. Each stack state that a composition applies produces one
 * event. Calls in one frame arrive as one change, and calls that cancel each other produce none.
 *
 * All functions are safe to call from any thread.
 *
 * @param maxEvents the number of events that [snapshot] keeps. Older events are applied to
 *   [RouteTrace.initial] and dropped.
 * @param screenPolicy decides the label of each screen.
 * @param includeContent returns whether to record content that no `CircuitContent` shows. It gets
 *   an overlay, the `SubScreen` of a SubCircuit, or what identifies a presenter that another
 *   presenter runs: its screen, its name, or the presenter. Content that is left out adds nothing
 *   to the tree or the history, and the content inside it is nested in what contains it. The tracer
 *   leaves out content for which this function throws.
 * @param clock gives [RouteTrace.startEpochMillis]. The tracer reads it once, when it is created.
 * @param timeSource measures the time of each event. A test can pass a fake [clock] and
 *   [timeSource] to get the same times in every run.
 */
@ExperimentalCircuitApi
public class RouteTracer(
  maxEvents: Int = 200,
  screenPolicy: RouteScreenPolicy = RouteScreenPolicy.ClassNames,
  includeContent: (Any) -> Boolean = { true },
  clock: Clock = Clock.System,
  timeSource: TimeSource = TimeSource.Monotonic,
) {
  internal val recorder = RouteRecorder(maxEvents, screenPolicy, clock, timeSource)

  /** Receives reports from Circuit. [addRouteTracer] installs it. */
  internal val capture = RouteCapture(recorder, includeContent)

  /**
   * The live route tree. It always holds the state of the last applied composition. A collector
   * that is slower than the changes sees the latest tree and can miss trees between.
   */
  public val current: StateFlow<RouteTree> = recorder.current.asStateFlow()

  /** Returns the tree, the bounded history, and the diagnostics for a crash report. */
  public fun snapshot(): RouteTrace = recorder.snapshot()

  /**
   * Calls [listener] after each event, on the thread that caused the event and before that change
   * returns. Use it to copy the route to a crash reporter that has no error hook.
   *
   * Close the result to remove the listener.
   */
  public fun addListener(listener: Listener): AutoCloseable = recorder.addListener(listener)

  /**
   * Adds a breadcrumb to the history. Use it for state that the tracer cannot see, such as a tab or
   * a pager page held in presenter state.
   *
   * [name] and [attributes] do not pass through the [RouteScreenPolicy]. Pass only values that are
   * safe to export.
   */
  public fun mark(name: String, attributes: Map<String, String> = emptyMap()) {
    recorder.mark(name, attributes)
  }

  /** Receives each [RouteEvent] with the tree after it. */
  @ExperimentalCircuitApi
  public fun interface Listener {
    public fun onEvent(event: RouteEvent, tree: RouteTree)
  }
}

/**
 * Installs [tracer] on this builder. Event listener factories that are already set stay in place.
 *
 * One tracer can follow several [Circuit] instances. Their content then shares one tree.
 */
@ExperimentalCircuitApi
public fun Circuit.Builder.addRouteTracer(tracer: RouteTracer): Circuit.Builder =
  addEventListenerFactory(tracer.capture)

/**
 * Connects Circuit to a [RouteRecorder]. Screen hierarchy comes from the [EventListener] of each
 * `CircuitContent` and the chain of [CircuitContext.parent]. Navigation state comes from
 * [NavStackObserver], because the lifetime of content does not show what a stack holds.
 */
@OptIn(InternalCircuitApi::class, ExperimentalCircuitApi::class)
internal class RouteCapture(
  private val recorder: RouteRecorder,
  private val includeContent: (Any) -> Boolean,
) : NavStackObserver, CircuitInstrumentation {

  override fun onNavStackChanged(
    host: NavStackHost,
    parent: CircuitContext?,
    navStack: NavStackList<out NavStack.Record>?,
  ) {
    // NavStackList is newest first. The tracer keeps the order in which the path was built.
    val records = navStack?.map { RecordReport(it.key, it.screen) }?.asReversed().orEmpty()
    val currentIndex = navStack?.backwardItems?.count()
    recorder.stackChanged(host, parent?.nearestToken(), records, currentIndex)
  }

  override fun onNavStackDisposed(host: NavStackHost) {
    recorder.stackDisposed(host)
  }

  override fun create(screen: Screen, context: CircuitContext): EventListener {
    val record = context.navStackRecord
    val host = context.navStackHost
    val parent = context.parent
    // Content nested in the content of a record reports the same record and host as its parent.
    val isRecordContent =
      record != null &&
        host != null &&
        !(parent?.navStackRecord === record && parent.navStackHost === host)
    val token =
      if (isRecordContent) {
        recorder.stageRecordContent(host, record.key, screen, parent?.nearestToken())
      } else {
        recorder.stageContent(screen, parent?.nearestToken())
      }
    return listen(token, context)
  }

  override fun createForContent(source: Any, context: CircuitContext): EventListener =
    if (includes(source)) {
      listen(recorder.stageContent(source, context.parent?.nearestToken()), context)
    } else {
      // The context gets no token, so nested content finds the one of an outer context.
      EventListener.NONE
    }

  override fun createForPresenter(source: Any, parent: CircuitContext?): EventListener =
    if (includes(source)) {
      TokenListener(recorder, recorder.stageContent(source, parent?.nearestToken()))
    } else {
      EventListener.NONE
    }

  override suspend fun <Result> traceShow(source: Any, show: suspend () -> Result): Result {
    if (!includes(source)) {
      return show()
    }
    recorder.markContent("show", source)
    try {
      return show()
    } finally {
      recorder.markContent("close", source)
    }
  }

  /** Diagnostics must not crash the app, so content is left out when [includeContent] throws. */
  private fun includes(source: Any): Boolean =
    try {
      includeContent(source)
    } catch (_: Exception) {
      false
    }

  /** Returns the listener for [token], and lets content nested in [context] find it. */
  private fun listen(token: ContentToken, context: CircuitContext): EventListener {
    val tokens = context.tag<RouteTokens>() ?: RouteTokens().also { context.putTag(it) }
    tokens.byRecorder[recorder] = token
    return TokenListener(recorder, token)
  }

  private fun CircuitContext.nearestToken(): ContentToken? {
    var context: CircuitContext? = this
    while (context != null) {
      context.tag<RouteTokens>()?.byRecorder?.get(recorder)?.let {
        return it
      }
      context = context.parent
    }
    return null
  }
}

/** The token of a context for each tracer, so two tracers on one [Circuit] do not collide. */
private class RouteTokens {
  val byRecorder = HashMap<RouteRecorder, ContentToken>(1)
}

private class TokenListener(
  private val recorder: RouteRecorder,
  private val token: ContentToken,
) : EventListener {
  override fun onUnavailableContent(
    screen: Screen,
    presenter: Presenter<*>?,
    ui: Ui<*>?,
    context: CircuitContext,
  ) {
    recorder.markUnavailable(token)
  }

  @InternalCircuitApi
  override fun onEnterComposition() {
    recorder.enter(token)
  }

  override fun dispose() {
    recorder.dispose(token)
  }
}
