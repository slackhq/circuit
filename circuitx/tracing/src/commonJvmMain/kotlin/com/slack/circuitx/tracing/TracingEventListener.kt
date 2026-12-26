// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing

import androidx.tracing.PropagationToken
import androidx.tracing.Tracer
import com.slack.circuit.foundation.EventListener
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.Ui

/**
 * Records the presenter and UI work of one screen instance as trace sections on the composing
 * thread.
 *
 * Circuit calls the before and after callbacks in pairs on one thread, and one pair ends before the
 * next starts. One [section] field is enough to hold the open section.
 *
 * @param navigationToken The flow of the navigation that led to this screen, if any. The sections
 *   up to the first `Ui.Content` call join the flow. Later recompositions do not.
 */
internal class TracingEventListener(
  private val tracing: CircuitTracing,
  private val screen: Screen,
  private var navigationToken: PropagationToken?,
) : EventListener {
  private val name by lazy(LazyThreadSafetyMode.NONE) { tracing.nameOf(screen) }
  private var section: AutoCloseable? = null
  private var presentCount = 0L
  private var contentCount = 0L
  private var lastStateClass: Class<*>? = null

  override fun onBeforeCreatePresenter(
    screen: Screen,
    navigator: Navigator,
    context: CircuitContext,
  ) {
    begin(CREATE_PRESENTER)
  }

  override fun onAfterCreatePresenter(
    screen: Screen,
    navigator: Navigator,
    presenter: Presenter<*>?,
    context: CircuitContext,
  ) {
    end()
  }

  override fun onBeforeCreateUi(screen: Screen, context: CircuitContext) {
    begin(CREATE_UI)
  }

  override fun onAfterCreateUi(screen: Screen, ui: Ui<*>?, context: CircuitContext) {
    end()
  }

  override fun onUnavailableContent(
    screen: Screen,
    presenter: Presenter<*>?,
    ui: Ui<*>?,
    context: CircuitContext,
  ) {
    val tracer = enabledTracer()
    if (tracer != null) {
      tracer.instant(
        category = CircuitTracing.CATEGORY,
        name = "$UNAVAILABLE $name",
        token = navigationToken,
      ) {
        addMetadataEntry("presenter", presenter != null)
        addMetadataEntry("ui", ui != null)
      }
    }
    navigationToken = null
  }

  override fun onBeforePresent() {
    presentCount++
    begin(PRESENT, presentCount)
  }

  override fun onAfterPresent() {
    end()
  }

  override fun onBeforeContent() {
    contentCount++
    begin(CONTENT, contentCount)
    // The navigation flow ends at the first content call. Later calls are recompositions.
    navigationToken = null
  }

  override fun onAfterContent() {
    end()
  }

  override fun onState(state: CircuitUiState) {
    // A presenter emits a state for every recomposition. A change of state class is rarer and
    // usually marks a milestone, such as loading to loaded.
    val stateClass = state.javaClass
    if (stateClass == lastStateClass) {
      return
    }
    lastStateClass = stateClass
    enabledTracer()
      ?.instant(
        category = CircuitTracing.CATEGORY,
        name = "$STATE $name: ${stateClass.simpleName}",
      )
  }

  override fun dispose() {
    // A section is still open here only when the call that it measures threw. Close it so the
    // sections that follow on this thread do not nest inside it.
    end()
    enabledTracer()?.instant(category = CircuitTracing.CATEGORY, name = "$DISPOSE $name")
  }

  /**
   * Returns the tracer when its Circuit category is enabled. Callers check this before every event,
   * because not every tracer call checks the category itself.
   */
  private fun enabledTracer(): Tracer? {
    return tracing.currentTracer.takeIf { it.isCategoryEnabled(CircuitTracing.CATEGORY) }
  }

  private fun begin(event: String, count: Long = 0L) {
    val tracer = enabledTracer() ?: return
    section =
      tracer.beginSection(
        category = CircuitTracing.CATEGORY,
        name = "$event $name",
        token = navigationToken,
      ) {
        if (count > 0L) {
          addMetadataEntry("count", count)
        }
      }
  }

  private fun end() {
    section?.close()
    section = null
  }

  private companion object {
    const val CREATE_PRESENTER = "Circuit.createPresenter"
    const val CREATE_UI = "Circuit.createUi"
    const val PRESENT = "Circuit.present"
    const val CONTENT = "Circuit.content"
    const val STATE = "Circuit.state"
    const val UNAVAILABLE = "Circuit.unavailable"
    const val DISPOSE = "Circuit.dispose"
  }
}
