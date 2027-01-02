// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing

import androidx.compose.runtime.Stable
import androidx.tracing.DelicateTracingApi
import androidx.tracing.PropagationToken
import androidx.tracing.Tracer
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitInstrumentation
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.foundation.navStackRecord
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.screen.Screen
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.withContext

/**
 * Records Circuit screens and navigation as
 * [AndroidX Tracing](https://developer.android.com/topic/performance/tracing/in-process-tracing)
 * events.
 *
 * Install it on a [Circuit] with [addTracing] to record presenter and UI work for each screen. Wrap
 * a `NavStack` with [rememberTracingNavStack] to record navigation. Wrap a presenter that Circuit
 * did not create with `Presenter.traced` to record it inside the presenter that runs it.
 *
 * ```kotlin
 * val circuit = Circuit.Builder()
 *   .addPresenterFactory(presenterFactory)
 *   .addUiFactory(uiFactory)
 *   .addTracing()
 *   .build()
 * ```
 *
 * The extensions find the instance through the local [Circuit], so only [addTracing] needs it.
 *
 * No events are recorded until the application installs a trace driver, such as the one in
 * `androidx.tracing:tracing-wire`.
 *
 * @param tracer Returns the tracer that receives events. It is called for each event, because
 *   [Tracer.global] changes when a driver is installed. A driver that is installed after this
 *   instance is created then still receives events.
 * @param screenName Returns the name of a screen in event names. Keep it stable, short, and free of
 *   user data, because it is called for every screen and its result is written to the trace. The
 *   default is the class name without its package, such as `Home.Detail` for a nested class. A
 *   minified build needs keep rules or a custom function to produce readable names.
 * @param includeContent Returns whether to record content that no `CircuitContent` shows. It gets
 *   an overlay, the `SubScreen` of a SubCircuit, or what identifies a presenter that another
 *   presenter runs: its screen, its name, or the presenter. It is called when that content starts,
 *   and also when an overlay is shown. Screens inside content that is left out are still recorded.
 * @param nanoTime Returns a monotonic time in nanoseconds. It limits how long after a navigation or
 *   a show call the content can still link to it. Tests can pass a fake clock. The timestamps of
 *   events come from the tracer.
 */
@Stable
@OptIn(InternalCircuitApi::class)
public class CircuitTracing(
  private val tracer: () -> Tracer = { Tracer.global },
  private val screenName: (Screen) -> String = DefaultScreenName,
  private val includeContent: (Any) -> Boolean = { true },
  private val nanoTime: () -> Long = System::nanoTime,
) : EventListener.Factory, CircuitInstrumentation {

  /**
   * The most recent navigation that changed the current record. One slot is enough, because the
   * destination composes right after the navigation. A newer navigation replaces an unclaimed one.
   */
  private val pendingNavigation = AtomicReference<PendingNavigation?>()

  /** The flow of each suspended [traceShow] call, by its source. The shown content joins it. */
  private val openShows: MutableMap<Any, PropagationToken> =
    Collections.synchronizedMap(IdentityHashMap())

  internal val currentTracer: Tracer
    get() = tracer()

  /** Returns the event name of [source], which is a screen, a name, or an object named by class. */
  internal fun nameOf(source: Any): String =
    when (source) {
      is Screen -> screenName(source)
      is String -> source
      else -> classNameOf(source)
    }

  /** Remembers [token] so the content of the record with [recordKey] can continue its flow. */
  internal fun onNavigated(recordKey: String, token: PropagationToken) {
    pendingNavigation.set(PendingNavigation(recordKey, token, nanoTime()))
  }

  override fun create(screen: Screen, context: CircuitContext): EventListener {
    return TracingEventListener(
      tracing = this,
      source = screen,
      flowToken = claimNavigation(context) ?: showFlow(context),
    )
  }

  @InternalCircuitApi
  override fun createForContent(source: Any, context: CircuitContext): EventListener {
    if (!includeContent(source)) {
      return EventListener.NONE
    }
    val token = openShows[source]
    context.putTag(token?.let { ShowFlow(it, nanoTime()) })
    return TracingEventListener(tracing = this, source, flowToken = token)
  }

  @InternalCircuitApi
  override fun createForPresenter(source: Any, parent: CircuitContext?): EventListener =
    if (includeContent(source)) {
      TracingEventListener(tracing = this, source, flowToken = null)
    } else {
      EventListener.NONE
    }

  /**
   * Records [show] as a coroutine section. The section closes when [show] suspends and opens again
   * when it resumes, and a flow links both parts with the content that is shown in between.
   *
   * This does the work of [Tracer.traceCoroutine], which also records each exception. A caller that
   * leaves the composition cancels [show], and that is not a failure.
   */
  @InternalCircuitApi
  @OptIn(DelicateTracingApi::class)
  override suspend fun <Result> traceShow(source: Any, show: suspend () -> Result): Result {
    val tracer = currentTracer
    if (!tracer.isCategoryEnabled(CATEGORY) || !includeContent(source)) {
      return show()
    }
    val section =
      tracer.beginCoroutineSection(
        category = CATEGORY,
        name = "Circuit.show ${nameOf(source)}",
        token = null,
      ) {}
    val token = section.propagationToken
    // A later begin can reuse the section object, so keep what closes this one.
    val closeable = section.closeable
    openShows[source] = token
    try {
      // The element follows the coroutine, and closes and opens the section as it suspends.
      return withContext(token.contextElementOrNull() ?: EmptyCoroutineContext) { show() }
    } finally {
      // Another call can show the same source again. Its token must stay.
      openShows.remove(source, token)
      closeable.close()
    }
  }

  /**
   * Returns the flow of the pending navigation when [context] belongs to the content that the
   * navigation shows.
   *
   * Only the root content of the destination record can claim it. Content nested inside that record
   * has the same record, and would otherwise join the flow of a navigation that its record did not
   * claim, such as a navigation to a record that was already composed.
   *
   * A claim later than [CLAIM_WINDOW_NANOS] is dropped. That content was created for another
   * reason, and its timing would distort the latency of the navigation.
   */
  private fun claimNavigation(context: CircuitContext): PropagationToken? {
    val pending = pendingNavigation.get() ?: return null
    val record = context.navStackRecord ?: return null
    val isRecordRoot = context.parent?.navStackRecord !== record
    if (!isRecordRoot || pending.recordKey != record.key) {
      return null
    }
    if (!pendingNavigation.compareAndSet(pending, null)) {
      return null
    }
    return pending.token.takeIf { nanoTime() - pending.startNanos <= CLAIM_WINDOW_NANOS }
  }

  /**
   * Returns the flow of the show call when [context] belongs to a screen that is composed directly
   * in the shown content. A dialog composes its screens after its own content call ends, so this
   * uses the same time limit as a navigation. A screen that enters later is a separate change.
   */
  private fun showFlow(context: CircuitContext): PropagationToken? {
    val flow = context.parent?.tag<ShowFlow>() ?: return null
    return flow.token.takeIf { nanoTime() - flow.startNanos <= CLAIM_WINDOW_NANOS }
  }

  public companion object {
    /** The category of presenter and UI events. */
    public const val CATEGORY: String = "circuit"

    /** The category of navigation events. */
    public const val NAVIGATION_CATEGORY: String = "circuit.navigation"

    /** The instance that [addTracing] and [rememberTracingNavStack] use by default. */
    public val Default: CircuitTracing = CircuitTracing()
  }
}

/**
 * Adds [tracing] to this builder's event listeners with [Circuit.Builder.addEventListenerFactory].
 *
 * Event listener factories that are already set keep receiving every event. A trace section
 * includes the callbacks of listeners that are added after [tracing] and excludes those of
 * listeners that are added before it. Call this after [Circuit.Builder.eventListenerFactory],
 * because that function replaces every factory.
 */
public fun Circuit.Builder.addTracing(
  tracing: CircuitTracing = CircuitTracing.Default
): Circuit.Builder = addEventListenerFactory(tracing)

/** A [CircuitContext] tag with the flow of the [CircuitTracing.traceShow] call of its content. */
private class ShowFlow(val token: PropagationToken, val startNanos: Long)

private class PendingNavigation(
  val recordKey: String,
  val token: PropagationToken,
  val startNanos: Long,
)

/**
 * How long a destination has to start composing after its navigation, and a screen after the
 * content that shows it. Composition normally starts in the next frame, so this only excludes
 * content that was created for another reason.
 */
internal const val CLAIM_WINDOW_NANOS: Long = 5_000_000_000L

internal val DefaultScreenName: (Screen) -> String = ::classNameOf

/** Returns the class name of [source] without its package, such as `Home.Detail`. */
internal fun classNameOf(source: Any): String =
  source.javaClass.name.substringAfterLast('.').replace('$', '.')
