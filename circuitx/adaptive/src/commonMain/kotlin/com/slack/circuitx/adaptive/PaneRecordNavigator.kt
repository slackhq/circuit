// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.adaptive

import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.Navigator.StateOptions
import com.slack.circuit.runtime.screen.PopResult
import com.slack.circuit.runtime.screen.Screen

/**
 * The navigator of the record with [recordKey], which sets [PaneHost.navigatingPane] while its
 * calls run. It finds the pane on each call, from the scene of the last composition, and wrappers
 * for one record are equal. A record that moves to another pane then keeps its presenter.
 */
@OptIn(ExperimentalCircuitAdaptiveApi::class)
internal class PaneRecordNavigator(
  private val delegate: Navigator,
  private val recordKey: String,
  private val host: PaneHost,
) : Navigator by delegate {

  override fun goTo(screen: Screen): Boolean = fromPane { delegate.goTo(screen) }

  override fun pop(result: PopResult?): Screen? = fromPane { delegate.pop(result) }

  override fun resetRoot(newRoot: Screen, options: StateOptions): List<Screen> = fromPane {
    delegate.resetRoot(newRoot, options)
  }

  override fun forward(): Boolean = fromPane { delegate.forward() }

  override fun backward(): Boolean = fromPane { delegate.backward() }

  private inline fun <T> fromPane(call: () -> T): T {
    val previous = host.navigatingPane
    host.navigatingPane = position()
    try {
      return call()
    } finally {
      host.navigatingPane = previous
    }
  }

  private fun position(): PanePosition {
    val scene = host.scene ?: return PanePosition.Single
    return when (recordKey) {
      scene.primaryKey -> PanePosition.Start
      scene.secondaryKey -> PanePosition.Middle
      else -> PanePosition.End
    }
  }

  override fun equals(other: Any?): Boolean {
    return other is PaneRecordNavigator &&
      delegate == other.delegate &&
      recordKey == other.recordKey &&
      host == other.host
  }

  override fun hashCode(): Int {
    var result = delegate.hashCode()
    result = 31 * result + recordKey.hashCode()
    result = 31 * result + host.hashCode()
    return result
  }
}
