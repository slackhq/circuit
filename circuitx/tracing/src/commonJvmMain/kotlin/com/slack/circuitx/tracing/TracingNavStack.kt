// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.tracing.ExperimentalContextPropagation
import com.slack.circuit.foundation.LocalCircuit
import com.slack.circuit.foundation.eventListenerFactories
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.navigation.NavStack.Record
import com.slack.circuit.runtime.screen.Screen

/**
 * Remembers a [NavStack] that records the navigation of [navStack] through [tracing], which is the
 * instance that [addTracing] installed on the local `Circuit`. Pass it if you call this outside
 * `CircuitCompositionLocals`, where the default is [CircuitTracing.Default].
 *
 * Pass the result to both `rememberCircuitNavigator` and `NavigableCircuitContent`:
 * ```kotlin
 * val navStack = rememberTracingNavStack(rememberSaveableNavStack(root = HomeScreen))
 * val navigator = rememberCircuitNavigator(navStack, onRootPop)
 * NavigableCircuitContent(navigator, navStack)
 * ```
 *
 * @see traced
 */
@ExperimentalCircuitApi
@Composable
public fun <R : Record> rememberTracingNavStack(
  navStack: NavStack<R>,
  tracing: CircuitTracing = localCircuitTracing(),
): NavStack<R> = remember(navStack, tracing) { navStack.traced(tracing) }

@OptIn(InternalCircuitApi::class)
@Composable
private fun localCircuitTracing(): CircuitTracing {
  val installed = LocalCircuit.current?.eventListenerFactories.orEmpty()
  return installed.firstNotNullOfOrNull { it as? CircuitTracing } ?: CircuitTracing.Default
}

/**
 * Returns a [NavStack] that records the navigation of this stack through [tracing].
 *
 * Every change of the stack goes through the result, whatever its source. This includes a
 * `Navigator` with interceptors, system back, and an answering navigator. The result records each
 * `push`, `pop`, `forward`, `backward`, and `restoreState` call as a trace section. A
 * `Navigator.resetRoot` call pops every record and then pushes or restores the new root, so it
 * shows as that series of sections.
 *
 * A call that changes the current record starts a flow. The first composition of the new current
 * record joins that flow when its `Circuit` has the same [tracing] installed.
 */
@ExperimentalCircuitApi
public fun <R : Record> NavStack<R>.traced(
  tracing: CircuitTracing = CircuitTracing.Default
): NavStack<R> {
  return if (this is TracingNavStack && this.tracing === tracing) {
    this
  } else {
    TracingNavStack(delegate = this, tracing = tracing)
  }
}

/**
 * Decorates [delegate] at the lowest layer of navigation, where every caller's change arrives.
 *
 * Reads and state saving go straight to [delegate]. Only calls that can change the current record
 * are traced.
 */
internal class TracingNavStack<R : Record>(
  private val delegate: NavStack<R>,
  val tracing: CircuitTracing,
) : NavStack<R> by delegate {

  override fun push(screen: Screen): Boolean = trace(PUSH, screen) { delegate.push(screen) }

  override fun push(record: R): Boolean = trace(PUSH, record.screen) { delegate.push(record) }

  override fun pop(): R? = trace(POP, delegate.currentRecord?.screen) { delegate.pop() }

  /**
   * Repeats the interface default here. Delegation would send it to [delegate], whose own [pop]
   * calls are not traced.
   */
  override fun popUntil(predicate: (R) -> Boolean): List<R> {
    return buildList {
      while (currentRecord?.let(predicate) == false) {
        val popped = pop() ?: break
        add(popped)
      }
    }
  }

  override fun forward(): Boolean = trace(FORWARD, screen = null) { delegate.forward() }

  override fun backward(): Boolean = trace(BACKWARD, screen = null) { delegate.backward() }

  override fun restoreState(screen: Screen): Boolean {
    return trace(RESTORE_STATE, screen) { delegate.restoreState(screen) }
  }

  override fun equals(other: Any?): Boolean {
    return other is TracingNavStack<*> && delegate == other.delegate && tracing === other.tracing
  }

  override fun hashCode(): Int = 31 * delegate.hashCode() + tracing.hashCode()

  /**
   * Runs [block] in a section named for [operation] and [screen].
   *
   * A call that changes the current record hands the section's flow to [tracing], which continues
   * it in the content of the new record. Record identity is compared, so a pop to a screen that
   * equals the popped one still counts as a change.
   */
  @OptIn(ExperimentalContextPropagation::class)
  private inline fun <T> trace(operation: String, screen: Screen?, crossinline block: () -> T): T {
    val tracer = tracing.currentTracer
    if (!tracer.isCategoryEnabled(CircuitTracing.NAVIGATION_CATEGORY)) {
      return block()
    }
    val before = delegate.currentRecord
    val token = tracer.tokenForManualPropagation()
    val name =
      if (screen == null) {
        operation
      } else {
        "$operation ${tracing.nameOf(screen)}"
      }
    val result =
      tracer.trace(
        category = CircuitTracing.NAVIGATION_CATEGORY,
        name = name,
        token = token,
        metadataBlock = {
          if (before != null) {
            addMetadataEntry("from", tracing.nameOf(before.screen))
          }
        },
      ) {
        block()
      }
    val after = delegate.currentRecord
    if (after != null && after !== before) {
      tracing.onNavigated(recordKey = after.key, token = token)
    }
    return result
  }

  private companion object {
    const val PUSH = "Circuit.push"
    const val POP = "Circuit.pop"
    const val FORWARD = "Circuit.forward"
    const val BACKWARD = "Circuit.backward"
    const val RESTORE_STATE = "Circuit.restoreState"
  }
}
