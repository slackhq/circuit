// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.navigation.NavStackList

/**
 * Identifies one [NavigableCircuitContent] call and the [NavStack] instance it shows.
 *
 * A host has no state. Compare hosts by identity. A [NavigableCircuitContent] that is given another
 * [NavStack] instance gets a new host.
 */
@InternalCircuitApi public class NavStackHost internal constructor()

/**
 * An [EventListener.Factory] that also receives the state of each [NavigableCircuitContent] that
 * uses its [Circuit].
 *
 * An [EventListener] cannot report this state. A decoration can show no record, can keep several
 * records composed, and can keep a popped record composed for an exit animation, so the lifetime of
 * content does not match the content of the stack.
 *
 * Both functions run after a composition is applied. They never run during composition. The order
 * of [onNavStackChanged] and [EventListener.onEnterComposition] for the content of a new record is
 * not defined, so an observer must accept content for a record that it has not seen yet.
 */
@InternalCircuitApi
public interface NavStackObserver : EventListener.Factory {
  /**
   * Called after each composition of the [NavigableCircuitContent] that [host] identifies. The
   * first call announces the host. A call can repeat the previous [navStack], so compare it with
   * the last one.
   *
   * @param parent the context of the [CircuitContent] that this navigation is nested in, or null.
   * @param navStack the state of the stack, or null if the stack is empty.
   */
  public fun onNavStackChanged(
    host: NavStackHost,
    parent: CircuitContext?,
    navStack: NavStackList<out NavStack.Record>?,
  )

  /**
   * Called when the [NavigableCircuitContent] that [host] identifies leaves the composition, or
   * when its [Circuit] changes to one with another event listener factory.
   *
   * A [Circuit] with several factories combines them in one, so adding a factory makes another one.
   * An observer that both circuits share then gets this call, followed by [onNavStackChanged] for
   * the same [host]. The content for the new [Circuit] is created before this call.
   *
   * The order of this call and the disposal of the record content is not defined. Record content is
   * movable content, and Compose releases it apart from the rest of the composition.
   */
  public fun onNavStackDisposed(host: NavStackHost)
}

/**
 * The host of the record that this context's content belongs to, or null for [CircuitContent]
 * outside the record content of a [NavigableCircuitContent].
 *
 * It is set together with [navStackRecord]. Content nested in a record's content reports the same
 * host and record.
 */
@InternalCircuitApi
public val CircuitContext.navStackHost: NavStackHost?
  get() = tag<NavStackHostTag>()?.host

/** Holds the host as a [CircuitContext] tag under a key that other tags cannot collide with. */
@OptIn(InternalCircuitApi::class) internal class NavStackHostTag(val host: NavStackHost)

/** The host of the record whose content is composing. Provided with [LocalNavStackRecord]. */
@OptIn(InternalCircuitApi::class)
internal val LocalNavStackHost = staticCompositionLocalOf<NavStackHost?> { null }

/**
 * Remembers the [NavStackHost] for [navStack] and reports the stack to [circuit]'s event listener
 * factory, if that factory is a [NavStackObserver].
 *
 * Call this before any early return, so a stack that is empty or shows no record is still reported.
 */
@OptIn(InternalCircuitApi::class)
@Composable
internal fun rememberObservedNavStackHost(navStack: NavStack<*>, circuit: Circuit): NavStackHost {
  val host = remember(navStack) { NavStackHost() }
  val observer = circuit.eventListenerFactory as? NavStackObserver ?: return host
  val parent = LocalCircuitContext.current
  val snapshot = navStack.snapshot()
  DisposableEffect(host, observer) { onDispose { observer.onNavStackDisposed(host) } }
  SideEffect { observer.onNavStackChanged(host, parent, snapshot) }
  return host
}
