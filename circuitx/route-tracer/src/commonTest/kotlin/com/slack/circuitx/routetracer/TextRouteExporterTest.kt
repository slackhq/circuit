// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class TextRouteExporterTest {

  private fun trace(maxEvents: Int = 1000): RouteTrace {
    val time = TestTimeSource()
    val recorder = testRecorder(maxEvents = maxEvents, timeSource = time)
    val outer = Any()
    val inner = Any()
    recorder.report(outer, "[Home]")
    time += 12.seconds
    recorder.report(outer, "Home [Inbox]")
    time += 6250.milliseconds
    recorder.report(outer, "Home Inbox [Thread]")
    time += 2750.milliseconds
    recorder.report(outer, "Home [Inbox] Thread")
    val inbox = recorder.compose(outer, "Inbox")
    recorder.report(inner, "Account [Notifications]", parent = inbox)
    recorder.mark("tab", mapOf("name" to "Unread"))
    time += 500.milliseconds
    recorder.dispose(recorder.stageContent(NamedScreen("Composer"), inbox))
    recorder.stageContent(NamedScreen("Preview"), inbox)
    time += 40.milliseconds
    return recorder.snapshot()
  }

  @Test
  fun writesTheRouteAndTheDiagnostics() {
    assertEquals(
      """
      Current    Home > Inbox [Account > Notifications]
      Forward    Thread
      Opening    Preview
      Abandoned  Composer, 40 ms ago
      Recent     +0.0s (none) -> Home (initial), +12.0s Home -> Inbox (push), +18.2s Inbox -> Thread (push), +21.0s Thread -> Inbox (backward), +21.0s (none) -> Notifications (initial)
      Marks      +21.0s tab {name=Unread}
      History    7 events
      """
        .trimIndent(),
      trace().export(TextRouteExporter()),
    )
  }

  @Test
  fun saysHowManyEventsWereDropped() {
    val text = trace(maxEvents = 3).export(TextRouteExporter())

    assertTrue(text.endsWith("History    3 events, 4 earlier events omitted"), text)
    assertTrue(text.startsWith("Current    Home > Inbox [Account > Notifications]\n"), text)
  }

  @Test
  fun dropsTheOldestTransitionsToFit() {
    val text = trace().export(TextRouteExporter(maxLength = 260))

    assertTrue(text.length <= 260, text)
    assertTrue("(none) -> Home (initial)" !in text, text)
    assertTrue("(none) -> Notifications (initial)" in text, text)
    assertTrue(text.contains("History    7 events"), text)
  }

  @Test
  fun printsTheAttributesOfALabel() {
    val recorder =
      testRecorder(
        policy = { screen ->
          val name = (screen as NamedScreen).name
          ScreenLabel(name.substringBefore('#'), mapOf("id" to name.substringAfter('#')))
        }
      )
    val host = Any()
    recorder.report(host, "[Pet#1]")
    recorder.report(host, "[Pet#2]")

    val text = recorder.snapshot().export(TextRouteExporter())
    assertTrue("Current    Pet(id=2)\n" in text, text)
    assertTrue("Pet(id=1) -> Pet(id=2) (reset)" in text, text)
    // The one-line path names screens only, unless the caller asks for attributes.
    assertEquals("Pet", recorder.current.value.toPathString())
    assertEquals("Pet(id=2)", recorder.current.value.toPathString(attributes = true))
  }

  @Test
  fun anEmptyTraceHasNoRoute() {
    assertEquals(
      """
      Current    (none)
      Forward    (none)
      Opening    (none)
      Abandoned  (none)
      Recent     (none)
      History    0 events
      """
        .trimIndent(),
      testRecorder().snapshot().export(TextRouteExporter()),
    )
  }
}
