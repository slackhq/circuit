// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.screen.Screen
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/** A screen whose label is [name]. The record key of a test stack is also the name. */
internal data class NamedScreen(val name: String) : Screen

internal val NamePolicy = RouteScreenPolicy { ScreenLabel((it as NamedScreen).name) }

/** A clock that always shows the same time. */
internal class FixedClock(private val epochMillis: Long) : Clock {
  override fun now(): Instant = Instant.fromEpochMilliseconds(epochMillis)
}

internal fun testRecorder(
  maxEvents: Int = 1000,
  maxTransitions: Int = 64,
  policy: RouteScreenPolicy = NamePolicy,
  timeSource: TimeSource = TestTimeSource(),
): RouteRecorder =
  RouteRecorder(
    maxEvents = maxEvents,
    policy = policy,
    clock = FixedClock(0),
    timeSource = timeSource,
    maxTransitions = maxTransitions,
    salt = 42,
  )

/**
 * Reports the state of [host] from a short description, root first, such as `"A [B] C"`. The
 * bracket marks the current record. An empty string is an empty stack.
 */
internal fun RouteRecorder.report(host: Any, state: String, parent: ContentToken? = null) {
  val names = state.split(' ').filter { it.isNotEmpty() }
  val current = names.indexOfFirst { it.startsWith('[') }.takeIf { it >= 0 }
  stackChanged(
    host,
    parent,
    names.map { it.trim('[', ']') }.map { RecordReport(it, NamedScreen(it)) },
    current,
  )
}

/** Stages and enters the content of the record [name] of [host]. */
internal fun RouteRecorder.compose(host: Any, name: String): ContentToken =
  stageRecordContent(host, name, NamedScreen(name)).also(::enter)

/** Stages and enters content nested under [parent]. */
internal fun RouteRecorder.composeNested(name: String, parent: ContentToken?): ContentToken =
  stageContent(NamedScreen(name), parent).also(::enter)

/** The tree without ids, so tests can state it in full. */
internal fun RouteTree.shape(): String = dump().replace(Regex(" [rc][0-9a-z]+(?= \\(|\\n)"), "")

internal fun RouteRecorder.lastKind(): RouteTransition.Kind? =
  snapshot().transitions.lastOrNull()?.kind
