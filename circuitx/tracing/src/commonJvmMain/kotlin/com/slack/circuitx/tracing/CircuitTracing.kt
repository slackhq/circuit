// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing

import androidx.compose.runtime.Stable
import androidx.tracing.PropagationToken
import androidx.tracing.Tracer
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.foundation.navStackRecord
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.screen.Screen
import java.util.concurrent.atomic.AtomicReference

/**
 * Records Circuit screens and navigation as
 * [AndroidX Tracing](https://developer.android.com/topic/performance/tracing/in-process-tracing)
 * events.
 *
 * Install it on a [Circuit] with [addTracing] to record presenter and UI work for each screen. Wrap
 * a `NavStack` with [rememberTracingNavStack] to record navigation. Use the same instance for both,
 * so a navigation event links to the first composition of its destination.
 *
 * ```kotlin
 * val circuit = Circuit.Builder()
 *   .addPresenterFactory(presenterFactory)
 *   .addUiFactory(uiFactory)
 *   .addTracing()
 *   .build()
 * ```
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
 * @param nanoTime Returns a monotonic time in nanoseconds. It limits how long after a navigation
 *   the destination can still link to it. Tests can pass a fake clock. The timestamps of events
 *   come from the tracer.
 */
@Stable
public class CircuitTracing(
  private val tracer: () -> Tracer = { Tracer.global },
  private val screenName: (Screen) -> String = DefaultScreenName,
  private val nanoTime: () -> Long = System::nanoTime,
) : EventListener.Factory {

  /**
   * The most recent navigation that changed the current record. One slot is enough, because the
   * destination composes right after the navigation. A newer navigation replaces an unclaimed one.
   */
  private val pendingNavigation = AtomicReference<PendingNavigation?>()

  internal val currentTracer: Tracer
    get() = tracer()

  internal fun nameOf(screen: Screen): String = screenName(screen)

  /** Remembers [token] so the content of the record with [recordKey] can continue its flow. */
  internal fun onNavigated(recordKey: String, token: PropagationToken) {
    pendingNavigation.set(PendingNavigation(recordKey, token, nanoTime()))
  }

  override fun create(screen: Screen, context: CircuitContext): EventListener {
    return TracingEventListener(
      tracing = this,
      screen = screen,
      navigationToken = claimNavigation(context),
    )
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
  @OptIn(InternalCircuitApi::class)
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

private class PendingNavigation(
  val recordKey: String,
  val token: PropagationToken,
  val startNanos: Long,
)

/**
 * How long a destination has to start composing after its navigation. Composition normally starts
 * in the next frame, so this only excludes content that was created for another reason.
 */
internal const val CLAIM_WINDOW_NANOS: Long = 5_000_000_000L

internal val DefaultScreenName: (Screen) -> String = { screen ->
  screen.javaClass.name.substringAfterLast('.').replace('$', '.')
}
