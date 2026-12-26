// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.runtime.CircuitUiState

/** Runs [block] with a trace driver that records every event, then closes the driver. */
internal fun traceTest(block: (TraceDriverFixture) -> Unit) {
  TraceDriverFixture().use(block)
}

/**
 * Returns a traced [Circuit] where [HomeScreen] and [DetailScreen] present [state], and
 * [ChildScreen] is static. [MissingScreen] has no presenter and no UI.
 */
internal fun testCircuit(
  tracing: CircuitTracing,
  state: State<TestState> = mutableStateOf(TestState.Loading),
): Circuit =
  Circuit.Builder()
    .addPresenter<HomeScreen, TestState>(StatePresenter(state))
    .addUi<HomeScreen, TestState> { _, _ -> }
    .addPresenter<DetailScreen, TestState>(StatePresenter(state))
    .addUi<DetailScreen, TestState> { _, _ -> }
    .addStaticUi<ChildScreen, CircuitUiState> { _, _ -> }
    .addTracing(tracing)
    .build()
