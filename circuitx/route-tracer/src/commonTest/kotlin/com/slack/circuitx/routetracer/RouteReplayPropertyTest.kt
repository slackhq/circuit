// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Feeds the same random reports, in orders that Compose would never produce, to a recorder with a
 * small event buffer and to one that keeps every event.
 *
 * The tree must change only through events, so every tree that the bounded recorder can rebuild
 * must equal the tree that the reference had after the same number of events.
 *
 * The seeds are split over several tests because Mocha stops a browser test after two seconds.
 */
class RouteReplayPropertyTest {

  @Test fun everyRetainedPrefixMatchesTheCompleteHistory1() = (0 until 15).forEach(::run)

  @Test fun everyRetainedPrefixMatchesTheCompleteHistory2() = (15 until 30).forEach(::run)

  @Test fun everyRetainedPrefixMatchesTheCompleteHistory3() = (30 until 45).forEach(::run)

  @Test fun everyRetainedPrefixMatchesTheCompleteHistory4() = (45 until 60).forEach(::run)

  private fun run(seed: Int) {
    val random = Random(seed)
    val bounded = testRecorder(maxEvents = 6)
    val reference = testRecorder(maxEvents = Int.MAX_VALUE)
    // The reference tree after each event. A replay of the complete history for each check is slow.
    val history = mutableListOf(RouteTree.Empty.dump())
    reference.addListener { _, tree -> history += tree.dump() }
    val hosts = List(3) { Any() }
    // Tokens of the two recorders, at the same index.
    val tokens = mutableListOf<Pair<ContentToken, ContentToken>>()
    val names = listOf("A", "B", "C", "D", "E")

    repeat(120) { step ->
      when (random.nextInt(8)) {
        0,
        1 -> {
          val host = hosts.random(random)
          val records = names.shuffled(random).take(random.nextInt(0, 5))
          val current = records.indices.randomOrNull(random)
          val state =
            records
              .mapIndexed { index, name ->
                if (index == current) {
                  "[$name]"
                } else {
                  name
                }
              }
              .joinToString(" ")
          // The first host is a root. The others can be nested in any content.
          val parent =
            tokens.randomOrNull(random).takeIf { host !== hosts[0] && random.nextBoolean() }
          bounded.report(host, state, parent?.first)
          reference.report(host, state, parent?.second)
        }
        2 -> {
          val host = hosts.random(random)
          val name = names.random(random)
          tokens +=
            bounded.stageRecordContent(host, name, NamedScreen(name)) to
              reference.stageRecordContent(host, name, NamedScreen(name))
        }
        3 -> {
          val parent = tokens.randomOrNull(random).takeIf { random.nextInt(4) != 0 }
          val name = "N${random.nextInt(3)}"
          tokens +=
            bounded.stageContent(NamedScreen(name), parent?.first) to
              reference.stageContent(NamedScreen(name), parent?.second)
        }
        4,
        5 ->
          tokens.randomOrNull(random)?.let { (first, second) ->
            bounded.enter(first)
            reference.enter(second)
          }
        6 ->
          tokens.randomOrNull(random)?.let { pair ->
            tokens -= pair
            bounded.dispose(pair.first)
            reference.dispose(pair.second)
          }
        else ->
          if (random.nextInt(4) == 0) {
            val host = hosts.random(random)
            bounded.stackDisposed(host)
            reference.stackDisposed(host)
          } else {
            bounded.mark("m", emptyMap())
            reference.mark("m", emptyMap())
          }
      }
      check(bounded, history, "seed $seed step $step")
    }
    assertEquals(history.last(), reference.snapshot().current.dump(), "seed $seed")

    // When everything has left the composition, nothing remains, in whatever order it left.
    tokens.shuffled(random).forEach { (first, _) -> bounded.dispose(first) }
    hosts.forEach(bounded::stackDisposed)
    assertEquals("", bounded.current.value.dump(), "seed $seed")
    assertEquals(0, bounded.hostCount, "seed $seed")
  }

  private fun check(bounded: RouteRecorder, history: List<String>, at: String) {
    val live = bounded.current.value
    assertEquals(history.last(), live.dump(), at)
    assertUniqueIds(live, at)

    val trace = bounded.snapshot()
    val dropped = trace.droppedEvents.toInt()
    assertEquals(history.size - 1, dropped + trace.events.size, at)
    assertEquals(live.dump(), trace.current.dump(), at)
    for (count in 0..trace.events.size) {
      assertEquals(history[dropped + count], trace.treeAfter(count).dump(), "$at prefix $count")
    }
  }

  private fun assertUniqueIds(tree: RouteTree, at: String) {
    val ids = mutableListOf<String>()
    fun visit(node: RouteNode) {
      ids += node.id
      node.children.forEach(::visit)
    }
    tree.roots.forEach(::visit)
    assertEquals(ids.size, ids.toSet().size, "$at ids $ids")
  }
}
