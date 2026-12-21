// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi

/**
 * Writes a [RouteTrace] as a few lines of text for a crash report or a log.
 *
 * ```text
 * Current    Home > Inbox > Settings [Account > Notifications]
 * Forward    Thread
 * Opening    (none)
 * Abandoned  Composer, 40 ms ago
 * Recent     +12.0s Inbox -> Thread (push), +18.2s Thread -> Inbox (pop)
 * History    57 events, 43 earlier events omitted
 * ```
 *
 * `Opening` and `Abandoned` name screens whose first composition did not finish. A screen that
 * throws in its first composition is in one of them and is not in `Current`.
 *
 * The text holds the name and the attributes of each [ScreenLabel].
 *
 * @param maxLength the longest text to return. The exporter drops the oldest transitions first.
 * @param recentTransitions the number of transitions and of marks to print.
 */
@ExperimentalCircuitApi
public class TextRouteExporter(
  private val maxLength: Int = 2048,
  private val recentTransitions: Int = 8,
) : RouteExporter<String> {

  override fun export(trace: RouteTrace): String {
    var count = recentTransitions
    var text = render(trace, count)
    while (text.length > maxLength && count > 0) {
      count--
      text = render(trace, count)
    }
    return text.take(maxLength)
  }

  private fun render(trace: RouteTrace, recent: Int): String = buildString {
    val tree = trace.current
    line("Current", tree.toPathString(attributes = true))
    line("Forward", tree.roots.flatMap { it.forwardNames() }.joinOrNone())
    line("Opening", trace.opening.map { "$it" }.joinOrNone())
    line(
      "Abandoned",
      trace.abandoned
        .map { "${it.screen}, ${formatAgo(trace.elapsedMillis - it.elapsedMillis)}" }
        .joinOrNone(),
    )
    line(
      "Recent",
      trace.transitions
        .takeLast(recent)
        .map { "${formatElapsed(it.elapsedMillis)} $it" }
        .joinOrNone(),
    )
    val marks = trace.events.filterIsInstance<RouteEvent.Mark>().takeLast(recent)
    if (marks.isNotEmpty()) {
      line(
        "Marks",
        marks.joinToString { mark ->
          val attributes =
            if (mark.attributes.isEmpty()) {
              ""
            } else {
              " ${mark.attributes}"
            }
          "${formatElapsed(mark.elapsedMillis)} ${mark.name}$attributes"
        },
      )
    }
    val omitted =
      if (trace.droppedEvents == 0L) {
        ""
      } else {
        ", ${trace.droppedEvents} earlier events omitted"
      }
    append("History".padEnd(LABEL_WIDTH)).append("${trace.events.size} events").append(omitted)
  }

  private fun StringBuilder.line(label: String, value: String) {
    append(label.padEnd(LABEL_WIDTH)).append(value).append('\n')
  }

  private fun List<String>.joinOrNone(): String =
    if (isEmpty()) {
      "(none)"
    } else {
      joinToString()
    }

  /** The forward history of every stack under this node. */
  private fun RouteNode.forwardNames(): List<String> {
    val own =
      if (this is RouteStack) {
        records.drop((currentIndex ?: -1) + 1).map { "${it.screen}" }
      } else {
        emptyList()
      }
    return own + children.flatMap { it.forwardNames() }
  }

  private companion object {
    const val LABEL_WIDTH = 11

    /** Such as `+12.3s`. */
    fun formatElapsed(millis: Long): String = "+${millis / 1000}.${millis % 1000 / 100}s"

    fun formatAgo(millis: Long): String =
      if (millis < 1000) {
        "$millis ms ago"
      } else {
        "${millis / 1000}.${millis % 1000 / 100} s ago"
      }
  }
}
