// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuitx.routetracer.RouteRecord.Composition

/**
 * Returns this tree with [event] applied.
 *
 * This function is the only way a tree changes. The tracer, [RouteTrace.treeAfter], and the
 * eviction of old events all use it, so the tree after event n always equals the tree after event
 * n-1 with event n applied.
 *
 * An event that names a node that is not in the tree changes nothing.
 */
internal fun RouteTree.reduce(event: RouteEvent): RouteTree =
  when (event) {
    is RouteEvent.StackUpdated -> updateStack(event)
    is RouteEvent.StackRemoved -> replaceNode(event.stackId) { null }
    is RouteEvent.ContentAttached -> attachContent(event)
    is RouteEvent.ContentDetached -> detachContent(event.contentId)
    is RouteEvent.Mark -> this
  }

/** Returns the node with [id], or null. */
internal fun RouteTree.findNode(id: String): RouteNode? = roots.findNode(id)

private fun List<RouteNode>.findNode(id: String): RouteNode? {
  for (node in this) {
    if (node.id == id) {
      return node
    }
    node.children.findNode(id)?.let {
      return it
    }
  }
  return null
}

/** Returns the stack that holds the record with [recordId] in its records or outgoing records. */
internal fun RouteTree.findStackOfRecord(recordId: String): RouteStack? =
  roots.findStackOfRecord(recordId)

private fun List<RouteNode>.findStackOfRecord(recordId: String): RouteStack? {
  for (node in this) {
    if (node is RouteStack && node.children.any { it.id == recordId }) {
      return node
    }
    node.children.findStackOfRecord(recordId)?.let {
      return it
    }
  }
  return null
}

private fun RouteTree.updateStack(event: RouteEvent.StackUpdated): RouteTree {
  val old = findNode(event.stackId) as? RouteStack
  if (old == null) {
    val added =
      RouteStack(
        id = event.stackId,
        records = event.records.map { RouteRecord(it.id, it.screen, Composition.NotComposed) },
        currentIndex = event.currentIndex,
      )
    return addChild(event.parentId, added)
  }
  // A stack keeps its position. A record that is still present, or that returns from the outgoing
  // records, keeps its composition state and its children.
  val known = old.children.associateBy { it.id }
  val newIds = event.records.mapTo(HashSet()) { it.id }
  val records =
    event.records.map { entry ->
      known[entry.id] as? RouteRecord
        ?: RouteRecord(entry.id, entry.screen, Composition.NotComposed)
    }
  // A record that left and still composes is outgoing until its content is detached.
  val outgoing =
    old.outgoing.filter { it.id !in newIds } +
      old.records.filter { it.id !in newIds && it.composition != Composition.NotComposed }
  val updated = RouteStack(old.id, records, event.currentIndex, outgoing)
  return replaceNode(old.id) { updated }
}

private fun RouteTree.attachContent(event: RouteEvent.ContentAttached): RouteTree {
  val composition =
    if (event.available) {
      Composition.Composed
    } else {
      Composition.Unavailable
    }
  val record = findNode(event.contentId) as? RouteRecord
  if (record != null) {
    return replaceNode(record.id) {
      RouteRecord(record.id, record.screen, composition, record.children)
    }
  }
  if (findNode(event.contentId) != null) {
    return this
  }
  return addChild(event.parentId, RouteContent(event.contentId, event.screen, event.available))
}

private fun RouteTree.detachContent(contentId: String): RouteTree {
  val stack = findStackOfRecord(contentId) ?: return replaceNode(contentId) { null }
  val isOutgoing = stack.outgoing.any { it.id == contentId }
  return replaceNode(contentId) { node ->
    if (isOutgoing) {
      null
    } else {
      RouteRecord(node.id, (node as RouteRecord).screen, Composition.NotComposed)
    }
  }
}

/** Adds [child] under the node with [parentId], or at the root for null. */
private fun RouteTree.addChild(parentId: String?, child: RouteNode): RouteTree {
  if (parentId == null) {
    return RouteTree(roots + child)
  }
  return replaceNode(parentId) { parent ->
    when (parent) {
      is RouteRecord ->
        RouteRecord(parent.id, parent.screen, parent.composition, parent.children + child)
      is RouteContent ->
        RouteContent(parent.id, parent.screen, parent.available, parent.children + child)
      // A stack holds records only.
      is RouteStack -> parent
    }
  }
}

/**
 * Returns this tree with the node that has [id] replaced by the result of [transform], or removed
 * when the result is null. Nodes outside the path to that node keep their instance.
 */
private fun RouteTree.replaceNode(id: String, transform: (RouteNode) -> RouteNode?): RouteTree {
  val replaced = roots.replaceNode(id, transform)
  return if (replaced === roots) {
    this
  } else {
    RouteTree(replaced)
  }
}

private fun List<RouteNode>.replaceNode(
  id: String,
  transform: (RouteNode) -> RouteNode?,
): List<RouteNode> {
  for ((index, node) in withIndex()) {
    if (node.id == id) {
      val replacement = transform(node)
      if (replacement === node) {
        return this
      }
      return toMutableList().apply {
        if (replacement == null) {
          removeAt(index)
        } else {
          set(index, replacement)
        }
      }
    }
    val replacement = node.replaceInChildren(id, transform)
    if (replacement !== node) {
      return toMutableList().apply { set(index, replacement) }
    }
  }
  return this
}

private fun RouteNode.replaceInChildren(
  id: String,
  transform: (RouteNode) -> RouteNode?,
): RouteNode =
  when (this) {
    is RouteStack -> {
      val newRecords = records.replaceNode(id, transform)
      val newOutgoing = outgoing.replaceNode(id, transform)
      if (newRecords === records && newOutgoing === outgoing) {
        this
      } else {
        // A record is only replaced by a record. Only an outgoing record is ever removed, so the
        // current index stays valid.
        RouteStack(
          this.id,
          newRecords.filterIsInstance<RouteRecord>(),
          currentIndex,
          newOutgoing.filterIsInstance<RouteRecord>(),
        )
      }
    }
    is RouteRecord -> {
      val newChildren = children.replaceNode(id, transform)
      if (newChildren === children) {
        this
      } else {
        RouteRecord(this.id, screen, composition, newChildren)
      }
    }
    is RouteContent -> {
      val newChildren = children.replaceNode(id, transform)
      if (newChildren === children) {
        this
      } else {
        RouteContent(this.id, screen, available, newChildren)
      }
    }
  }

/**
 * Returns the structure of this tree as indented text, one node on each line. Tests compare trees
 * with it, because model classes use identity equality.
 */
internal fun RouteTree.dump(): String = buildString { roots.forEach { dumpNode(it, 0, "") } }

private fun StringBuilder.dumpNode(node: RouteNode, depth: Int, marker: String) {
  repeat(depth) { append("  ") }
  when (node) {
    is RouteStack -> {
      append("stack ").append(node.id).append('\n')
      node.records.forEachIndexed { index, record ->
        val recordMarker =
          if (index == node.currentIndex) {
            "* "
          } else {
            "- "
          }
        dumpNode(record, depth + 1, recordMarker)
      }
      node.outgoing.forEach { dumpNode(it, depth + 1, "~ ") }
    }
    is RouteRecord -> {
      append(marker).append(node.screen).append(' ').append(node.id)
      append(" (").append(node.composition.name).append(")\n")
      node.children.forEach { dumpNode(it, depth + 1, "") }
    }
    is RouteContent -> {
      append("content ").append(node.screen).append(' ').append(node.id)
      if (!node.available) {
        append(" (Unavailable)")
      }
      append('\n')
      node.children.forEach { dumpNode(it, depth + 1, "") }
    }
  }
}
