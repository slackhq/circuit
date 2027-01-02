// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.tracing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.screen.StaticScreen

internal data object HomeScreen : Screen

internal data class DetailScreen(val id: Int) : Screen

internal data object ChildScreen : StaticScreen

internal data object MissingScreen : Screen

internal class Settings {
  data object AboutScreen : StaticScreen
}

internal sealed interface TestState : CircuitUiState {
  data object Loading : TestState

  data class Loaded(val count: Int) : TestState
}

/** Emits whatever [state] holds, so a test controls recomposition and the state class. */
internal class StatePresenter(private val state: State<TestState>) : Presenter<TestState> {
  @Composable override fun present(): TestState = state.value
}
