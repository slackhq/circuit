// Copyright (C) 2022 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.star

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.SingletonImageLoader
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.retained.CircuitRetainedSettings
import com.slack.circuit.retained.ExperimentalCircuitRetainedApi
import com.slack.circuit.retained.RetainedValuesStoreProvider
import com.slack.circuit.star.di.AppGraph
import java.awt.Desktop
import java.net.URI

@OptIn(ExperimentalCircuitRetainedApi::class)
fun main() {
  CircuitRetainedSettings.useFirstParty = true
  val appGraph = AppGraph.create()
  SingletonImageLoader.setSafe { appGraph.imageLoader }
  application {
    val windowState =
      rememberWindowState(
        width = 1200.dp,
        height = 800.dp,
        position = WindowPosition(Alignment.Center),
      )
    var darkMode by remember { mutableStateOf(false) }
    val uriHandler = remember { DesktopUriHandler() }
    // The window's key handler needs the app state, which is created inside the window's content.
    var appState by remember { mutableStateOf<StarAppState?>(null) }
    Window(
      title = "STAR",
      state = windowState,
      onCloseRequest = ::exitApplication,
      alwaysOnTop = true,
      // In lieu of a global shortcut handler, we best-effort with this
      // https://youtrack.jetbrains.com/issue/CMP-5337
      onKeyEvent = { event ->
        when (event.key) {
          Key.W if event.isMetaPressed && event.type == KeyEventType.KeyDown -> {
            exitApplication()
            true
          }
          Key.U if event.isMetaPressed && event.type == KeyEventType.KeyDown -> {
            darkMode = !darkMode
            true
          }
          // Backpress ish
          Key.Escape -> {
            val state = appState
            if (state != null && state.backStack.size > 1) {
              state.navigator.pop()
              true
            } else {
              false
            }
          }
          else -> false
        }
      },
    ) {
      MenuBar {
        Menu("Data") {
          Item("Clear app data and quit") {
            appGraph.appDirs.clearAll()
            exitApplication()
          }
        }
      }
      CompositionLocalProvider(LocalUriHandler provides uriHandler) {
        RetainedValuesStoreProvider {
          // Must be inside the window, which provides the LifecycleOwner that Circuit's retained
          // state registry needs.
          CircuitCompositionLocals(appGraph.circuit) {
            val state = rememberStarAppState(useDarkTheme = darkMode)
            SideEffect { appState = state }
            StarCircuitApp(state = state)
          }
        }
      }
    }
  }
}

class DesktopUriHandler : UriHandler {
  override fun openUri(uri: String) {
    val desktop = Desktop.getDesktop()
    desktop.browse(URI.create(uri))
  }
}
