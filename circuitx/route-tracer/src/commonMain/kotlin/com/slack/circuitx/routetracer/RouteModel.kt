// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi

/**
 * What the tracer records for one screen. [name] identifies the screen type. [attributes] are
 * optional values that are safe to export.
 *
 * The two are separate so that a graph can keep one node for each screen type.
 */
@ExperimentalCircuitApi
public class ScreenLabel(
  public val name: String,
  public val attributes: Map<String, String> = emptyMap(),
) {
  /** Returns [name], followed by [attributes] when there are any: `Pet(id=4, tab=photos)`. */
  override fun toString(): String =
    if (attributes.isEmpty()) {
      name
    } else {
      attributes.entries.joinToString(prefix = "$name(", postfix = ")") { "${it.key}=${it.value}" }
    }

  @ExperimentalCircuitApi
  public companion object {
    /** A screen that the [RouteScreenPolicy] hid. The screen keeps its position in the tree. */
    public val Hidden: ScreenLabel = ScreenLabel("(hidden)")
  }
}

/**
 * The live route of an app: every `NavigableCircuitContent` and every `CircuitContent` that is
 * composed, in the order they appeared.
 *
 * A tree is immutable. Each change makes a new tree.
 */
@ExperimentalCircuitApi
public class RouteTree(public val roots: List<RouteNode>) {

  /**
   * Returns the route as one line, such as `Home > Inbox > Settings [Account > Notifications]`.
   *
   * A stack prints its records from the root to the current record. Brackets hold what is nested in
   * the current record. Forward history and outgoing records are left out.
   *
   * @param attributes whether to print [ScreenLabel.attributes] after each name.
   */
  public fun toPathString(attributes: Boolean = false): String =
    if (roots.isEmpty()) {
      "(none)"
    } else {
      roots.joinToString(" | ") { it.toPathString(attributes) }
    }

  @ExperimentalCircuitApi
  public companion object {
    /** A tree with no node. */
    public val Empty: RouteTree = RouteTree(emptyList())
  }
}

/** One node of a [RouteTree]. An [id] is unique in its tree and stable while the node lives. */
@ExperimentalCircuitApi
public sealed interface RouteNode {
  public val id: String
  public val children: List<RouteNode>
}

/**
 * One `NavigableCircuitContent`.
 *
 * [records] are in root-first order, the order in which the path was built. Records after
 * [currentIndex] are forward history. [currentIndex] is null when the stack is empty.
 *
 * [outgoing] holds records that left the stack and still compose, such as during an exit animation.
 * [children] are [records] followed by [outgoing].
 */
@ExperimentalCircuitApi
public class RouteStack(
  override val id: String,
  public val records: List<RouteRecord>,
  public val currentIndex: Int?,
  public val outgoing: List<RouteRecord> = emptyList(),
) : RouteNode {
  override val children: List<RouteNode>
    get() = records + outgoing

  /** The current record, or null when the stack is empty. */
  public val current: RouteRecord?
    get() = currentIndex?.let(records::getOrNull)
}

/** One record of a [RouteStack]. Its [children] are what is nested in the content of its screen. */
@ExperimentalCircuitApi
public class RouteRecord(
  override val id: String,
  public val screen: ScreenLabel,
  public val composition: Composition,
  override val children: List<RouteNode> = emptyList(),
) : RouteNode {
  /** Whether the content of a record is in the composition. */
  @ExperimentalCircuitApi
  public enum class Composition {
    /** The record is in the stack and its content is not composed. */
    NotComposed,
    /** The content is composed. */
    Composed,
    /** The content is composed and Circuit found no presenter or no UI for the screen. */
    Unavailable,
  }
}

/**
 * A `CircuitContent` that is not the content of a record. It is nested in a screen, or it stands
 * alone. [available] is false when Circuit found no presenter or no UI for the screen.
 *
 * Overlays, SubCircuits, and presenters that the presenter of a screen runs have this node too.
 */
@ExperimentalCircuitApi
public class RouteContent(
  override val id: String,
  public val screen: ScreenLabel,
  public val available: Boolean,
  override val children: List<RouteNode> = emptyList(),
) : RouteNode

/** A record by id and label, without its children. Events and transitions use it. */
@ExperimentalCircuitApi
public class RouteEntry(public val id: String, public val screen: ScreenLabel) {
  override fun toString(): String = "${screen.name}#$id"
}

/**
 * One change of the route tree. Each event is flat and complete, so a consumer can apply it without
 * the events before it.
 *
 * [sequence] increases by one for each event of a tracer. [elapsedMillis] is monotonic time from
 * the creation of the tracer.
 */
@ExperimentalCircuitApi
public sealed interface RouteEvent {
  public val sequence: Long
  public val elapsedMillis: Long

  /**
   * A stack appeared or changed. [records] is the complete stack in root-first order. [parentId] is
   * the node that the stack is nested in, or null for a stack at the root of the tree. [transition]
   * describes the change of the current record, or is null when it did not change.
   */
  @ExperimentalCircuitApi
  public class StackUpdated(
    override val sequence: Long,
    override val elapsedMillis: Long,
    public val stackId: String,
    public val parentId: String?,
    public val records: List<RouteEntry>,
    public val currentIndex: Int?,
    public val transition: RouteTransition?,
  ) : RouteEvent

  /**
   * A stack left the composition. Everything nested in it is removed with it. [transition] is null
   * when the stack had no current record.
   */
  @ExperimentalCircuitApi
  public class StackRemoved(
    override val sequence: Long,
    override val elapsedMillis: Long,
    public val stackId: String,
    public val transition: RouteTransition?,
  ) : RouteEvent

  /**
   * Content entered the composition. For the content of a record, [contentId] is the id of the
   * record and [parentId] is the id of its stack. An attached record gets this event again when
   * [available] changes.
   */
  @ExperimentalCircuitApi
  public class ContentAttached(
    override val sequence: Long,
    override val elapsedMillis: Long,
    public val contentId: String,
    public val parentId: String?,
    public val screen: ScreenLabel,
    public val available: Boolean,
  ) : RouteEvent

  /** Content left the composition. Everything nested in it is removed with it. */
  @ExperimentalCircuitApi
  public class ContentDetached(
    override val sequence: Long,
    override val elapsedMillis: Long,
    public val contentId: String,
  ) : RouteEvent

  /**
   * A breadcrumb from [RouteTracer.mark], or from an overlay. An overlay adds `show` and its label
   * when the app shows it, and `close` and its label when the call returns. It changes no node.
   */
  @ExperimentalCircuitApi
  public class Mark(
    override val sequence: Long,
    override val elapsedMillis: Long,
    public val name: String,
    public val attributes: Map<String, String>,
  ) : RouteEvent
}

/**
 * A change of the current record of one stack.
 *
 * [from] is null when the stack had no current record. [to] is null when the stack was removed or
 * became empty. [sequence] and [elapsedMillis] are those of the event that caused the change.
 */
@ExperimentalCircuitApi
public class RouteTransition(
  public val sequence: Long,
  public val elapsedMillis: Long,
  public val stackId: String,
  public val from: RouteEntry?,
  public val to: RouteEntry?,
  public val kind: Kind,
) {
  /**
   * Describes how the path from the root record to the current record changed. It does not say
   * which `Navigator` function ran. Calls in one frame arrive as one change.
   */
  @ExperimentalCircuitApi
  public enum class Kind {
    /** The first state of a stack. */
    Initial,
    /** The old path is the start of the new path. */
    Push,
    /** The new path is the start of the old path. */
    Pop,
    /** The records are the same and the current record moved toward the top. */
    Forward,
    /** The records are the same and the current record moved toward the root. */
    Backward,
    /** The root is the same and the paths end in different records. */
    Replace,
    /** The root record changed. */
    Reset,
    /** Any other change, such as a stack that was empty or was removed. */
    Other,
  }

  /** Such as `Inbox -> Thread(id=7) (push)`. */
  override fun toString(): String =
    "${from?.screen ?: "(none)"} -> ${to?.screen ?: "(none)"} (${kind.name.lowercase()})"
}

/** A screen whose first composition was abandoned, such as by an exception in its presenter. */
@ExperimentalCircuitApi
public class AbandonedScreen(public val screen: ScreenLabel, public val elapsedMillis: Long)

/**
 * One atomic read of a [RouteTracer]: the tree, the bounded history, and the diagnostics for a
 * crash report.
 *
 * @property initial the tree before the first of [events]. The tracer keeps a bounded number of
 *   events and applies each one that it drops to this tree.
 * @property droppedEvents the number of events that the tracer dropped before [events].
 * @property transitions changes of the current record of each stack. The tracer bounds this list
 *   apart from [events], so content events cannot push the navigation path out of a report.
 * @property opening screens whose first composition started and is not applied yet.
 * @property abandoned the last few screens whose first composition was abandoned, in the order in
 *   which they started. A screen that throws is the last one or contains the last one. Compose also
 *   abandons a composition that it cancels, so judge an entry by its time.
 * @property elapsedMillis the time of this read, on the clock of [RouteEvent.elapsedMillis].
 * @property startEpochMillis the wall-clock time at which the tracer was created.
 */
@ExperimentalCircuitApi
public class RouteTrace(
  public val initial: RouteTree,
  public val events: List<RouteEvent>,
  public val droppedEvents: Long,
  public val transitions: List<RouteTransition>,
  public val opening: List<ScreenLabel>,
  public val abandoned: List<AbandonedScreen>,
  public val elapsedMillis: Long,
  public val startEpochMillis: Long,
) {
  /** The tree after every event. */
  public val current: RouteTree by lazy(LazyThreadSafetyMode.PUBLICATION) { treeAfter(events.size) }

  /** Returns the tree after the first [eventCount] of [events]. `treeAfter(0)` is [initial]. */
  public fun treeAfter(eventCount: Int): RouteTree {
    require(eventCount in 0..events.size) { "eventCount $eventCount is not in 0..${events.size}" }
    var tree = initial
    for (index in 0 until eventCount) {
      tree = tree.reduce(events[index])
    }
    return tree
  }

  /** Passes this trace to [exporter]. */
  public fun <T> export(exporter: RouteExporter<T>): T = exporter.export(this)
}

/** Turns a [RouteTrace] into another form, such as text for a crash report or a diagram. */
@ExperimentalCircuitApi
public fun interface RouteExporter<out T> {
  public fun export(trace: RouteTrace): T
}

@OptIn(ExperimentalCircuitApi::class)
private fun RouteNode.toPathString(attributes: Boolean): String =
  when (this) {
    is RouteStack -> {
      val index = currentIndex
      if (index == null || records.isEmpty()) {
        "(empty)"
      } else {
        records
          .take(index + 1)
          .mapIndexed { position, record ->
            if (position == index) {
              record.toPathString(attributes)
            } else {
              record.screen.text(attributes)
            }
          }
          .joinToString(" > ")
      }
    }
    is RouteRecord -> screen.text(attributes) + children.toNestedPathString(attributes)
    is RouteContent -> screen.text(attributes) + children.toNestedPathString(attributes)
  }

@OptIn(ExperimentalCircuitApi::class)
private fun ScreenLabel.text(attributes: Boolean): String =
  if (attributes) {
    toString()
  } else {
    name
  }

@OptIn(ExperimentalCircuitApi::class)
private fun List<RouteNode>.toNestedPathString(attributes: Boolean): String =
  if (isEmpty()) {
    ""
  } else {
    joinToString(separator = ", ", prefix = " [", postfix = "]") { it.toPathString(attributes) }
  }
