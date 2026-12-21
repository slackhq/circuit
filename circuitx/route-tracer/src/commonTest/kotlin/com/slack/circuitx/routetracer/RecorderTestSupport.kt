// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.screen.Screen

/** A screen whose label is [name]. The record key of a test stack is also the name. */
internal data class NamedScreen(val name: String) : Screen

internal val NamePolicy = RouteScreenPolicy { ScreenLabel((it as NamedScreen).name) }

/** A clock that tests move by hand. */
internal class TestClock {
  var millis = 0L
}

internal fun testRecorder(
  maxEvents: Int = 1000,
  maxTransitions: Int = 64,
  policy: RouteScreenPolicy = NamePolicy,
  clock: TestClock = TestClock(),
): RouteRecorder =
  RouteRecorder(
    maxEvents = maxEvents,
    maxTransitions = maxTransitions,
    policy = policy,
    elapsedMillis = { clock.millis },
    startEpochMillis = 0,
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
