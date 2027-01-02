// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class RouteTracerTest {

  @Test
  fun aTraceUsesTheClockAndTheTimeSource() {
    val time = TestTimeSource()
    // The tracer counts from its creation, so earlier time does not matter.
    time += 700.milliseconds
    val tracer = RouteTracer(clock = FixedClock(1_000), timeSource = time)

    time += 1500.milliseconds
    tracer.mark("tab")
    time += 250.milliseconds

    val trace = tracer.snapshot()
    assertEquals(1_000, trace.startEpochMillis)
    assertEquals(1_500, trace.events.single().elapsedMillis)
    assertEquals(1_750, trace.elapsedMillis)
  }
}
