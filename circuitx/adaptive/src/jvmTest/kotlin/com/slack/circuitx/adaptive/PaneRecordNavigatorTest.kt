// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.adaptive

import androidx.compose.ui.unit.dp
import com.slack.circuit.foundation.NavEvent
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.screen.PopResult
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuitx.navigation.intercepting.InterceptedResult
import com.slack.circuitx.navigation.intercepting.InterceptingNavigator
import com.slack.circuitx.navigation.intercepting.NavigationContext
import com.slack.circuitx.navigation.intercepting.NavigationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PaneRecordNavigatorTest {
  private data object Detail : Screen

  private data object Rewritten : Screen

  private val host = PaneHost()
  private val recorder = PaneRecorder(host)
  private val intercepting = InterceptingNavigator(Navigator.NoOp, listOf(recorder))

  private fun split() {
    host.scene =
      PaneScene(primaryKey = "list", split = PaneSplit.Fixed(300.dp), secondaryKey = "middle")
  }

  @Test
  fun eachRecordReportsItsPane() {
    split()

    PaneRecordNavigator(intercepting, "list", host).goTo(Detail)
    PaneRecordNavigator(intercepting, "middle", host).goTo(Detail)
    PaneRecordNavigator(intercepting, "detail", host).pop()

    assertEquals(listOf<PanePosition?>(PanePosition.Start, PanePosition.Middle), recorder.goTos)
    assertEquals(listOf<PanePosition?>(PanePosition.End), recorder.pops)
    assertNull(host.navigatingPane)
  }

  @Test
  fun aRecordReportsSingleWhileNotSplit() {
    PaneRecordNavigator(intercepting, "list", host).goTo(Detail)

    assertEquals(listOf<PanePosition?>(PanePosition.Single), recorder.goTos)
  }

  @Test
  fun aRewriteKeepsThePane() {
    split()
    val rewrite =
      object : NavigationInterceptor {
        override fun goTo(screen: Screen, navigationContext: NavigationContext) =
          if (screen == Detail) {
            InterceptedResult.Rewrite(NavEvent.GoTo(Rewritten))
          } else {
            NavigationInterceptor.Skipped
          }
      }
    val navigator = InterceptingNavigator(Navigator.NoOp, listOf(rewrite, recorder))

    PaneRecordNavigator(navigator, "list", host).goTo(Detail)

    assertEquals(listOf<PanePosition?>(PanePosition.Start), recorder.goTos)
  }

  @Test
  fun aCallFromNoRecordHasNoPane() {
    intercepting.goTo(Detail)

    assertEquals(listOf<PanePosition?>(null), recorder.goTos)
  }

  private class PaneRecorder(private val host: PaneHost) : NavigationInterceptor {
    val goTos = mutableListOf<PanePosition?>()
    val pops = mutableListOf<PanePosition?>()

    override fun goTo(screen: Screen, navigationContext: NavigationContext): InterceptedResult {
      goTos += host.navigatingPane
      return NavigationInterceptor.Skipped
    }

    override fun pop(result: PopResult?, navigationContext: NavigationContext): InterceptedResult {
      pops += host.navigatingPane
      return NavigationInterceptor.Skipped
    }
  }
}
