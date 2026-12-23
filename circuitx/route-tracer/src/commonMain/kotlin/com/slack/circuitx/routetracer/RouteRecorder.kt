// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuitx.routetracer.RouteRecord.Composition
import com.slack.circuitx.routetracer.RouteTransition.Kind
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * One content that the tracer follows, from the start of its first composition to its disposal.
 *
 * @property nodeId the id of the tree node. The content of a record uses the id of its record.
 * @property stackHost the host of the stack, for the content of a record. Null for other content.
 * @property parent the nearest content above this one, or null at the root. For the content of a
 *   record, this is the content that shows the stack. The place in the tree comes from [stackHost].
 * @property order the position of this token among all tokens, in the order they were staged.
 */
internal class ContentToken(
  val nodeId: String,
  val label: ScreenLabel,
  val stackHost: Any?,
  val parent: ContentToken?,
  val order: Long,
) {
  var available = true
  var entered = false

  /** True when a token for the same record was disposed while this one was staged. */
  var inheritsNode = false
}

/** One record of a stack report: the key of the record and its screen. */
internal class RecordReport(val key: String, val screen: Screen)

/**
 * Holds the state of a [RouteTracer] and turns reports from Circuit into [RouteEvent]s.
 *
 * It has no dependency on Compose or on `circuit-foundation`. A host is any object with identity.
 *
 * Reports can arrive in any order. Compose does not define the order between the report of a stack
 * and the entry of its content. Content whose stack, record, or parent is not in the tree waits,
 * and is attached when what it needs arrives. The tree changes only through an event.
 *
 * A lock guards all state. Listeners run after the lock is released.
 *
 * Tests set [salt] to get the same record ids each time.
 */
internal class RouteRecorder(
  private val maxEvents: Int,
  private val policy: RouteScreenPolicy,
  clock: Clock,
  timeSource: TimeSource,
  private val maxTransitions: Int = 64,
  private val salt: Long = Random.nextLong(),
) {
  init {
    require(maxEvents > 0) { "maxEvents must be positive" }
    require(maxTransitions > 0) { "maxTransitions must be positive" }
  }

  /**
   * The last report of one host. It lives while the stack is reported or a token refers to it. When
   * the `Circuit` changes, the new content is staged before the old stack is disposed and before
   * the stack is reported again. The [id] must survive that, because the ids of the records contain
   * it.
   */
  private class StackState(val id: String) {
    /** The tokens for the content of records of this stack that are not disposed. */
    val tokens = HashSet<ContentToken>()
    var parent: ContentToken? = null
    var records: List<RecordReport> = emptyList()
    var currentIndex: Int? = null
    var reported = false
  }

  private class Abandoned(val token: ContentToken, val screen: AbandonedScreen)

  /** One [addListener] call. The same listener can be registered more than once. */
  private class Registration(val listener: RouteTracer.Listener)

  private class Emission(val event: RouteEvent, val tree: RouteTree)

  private val startEpochMillis = clock.now().toEpochMilliseconds()
  private val start = timeSource.markNow()

  private val lock = SynchronizedObject()

  // Everything below is guarded by the lock.
  private var tree = RouteTree.Empty
  private var initial = RouteTree.Empty
  private val events = ArrayDeque<RouteEvent>()
  private var droppedEvents = 0L
  private var nextSequence = 0L
  private val transitions = ArrayDeque<RouteTransition>()

  /** In the order in which the screens started. See [addAbandoned]. */
  private val abandoned = mutableListOf<Abandoned>()
  private val stacks = HashMap<Any, StackState>()
  private var stackCount = 0
  private var contentCount = 0
  private var nextOrder = 0L

  /** Tokens whose first composition started and is not applied. */
  private val staged = LinkedHashSet<ContentToken>()

  /** The token that owns each node id. */
  private val published = HashMap<String, ContentToken>()

  /** Entered tokens whose stack, record, or parent is not in the tree yet. */
  private val waiting = LinkedHashSet<ContentToken>()

  private var listeners = emptyList<Registration>()

  val current = MutableStateFlow(RouteTree.Empty)

  /** The number of hosts that the recorder holds. Tests use it to find leaks. */
  internal val hostCount: Int
    get() = synchronized(lock) { stacks.size }

  fun addListener(listener: RouteTracer.Listener): AutoCloseable {
    val registration = Registration(listener)
    synchronized(lock) { listeners = listeners + registration }
    return AutoCloseable { synchronized(lock) { listeners = listeners - registration } }
  }

  /** The time since this recorder was created. */
  private fun elapsedMillis(): Long = start.elapsedNow().inWholeMilliseconds

  fun snapshot(): RouteTrace =
    synchronized(lock) {
      RouteTrace(
        initial = initial,
        events = events.toList(),
        droppedEvents = droppedEvents,
        transitions = transitions.toList(),
        opening = staged.map { it.label },
        abandoned = abandoned.map { it.screen },
        elapsedMillis = elapsedMillis(),
        startEpochMillis = startEpochMillis,
      )
    }

  fun mark(name: String, attributes: Map<String, String>) = mutate {
    emit(RouteEvent.Mark(nextSequence, elapsedMillis(), name, attributes.toMap()))
  }

  /** Adds a breadcrumb for [action] on content, with the label that the policy gives [source]. */
  fun markContent(action: String, source: Any) = mutate {
    val label = labelOf(source)
    emit(RouteEvent.Mark(nextSequence, elapsedMillis(), "$action ${label.name}", label.attributes))
  }

  /** Reports the complete state of the stack of [host]. [records] are in root-first order. */
  fun stackChanged(
    host: Any,
    parent: ContentToken?,
    records: List<RecordReport>,
    currentIndex: Int?,
  ) = mutate {
    val state = stackState(host)
    state.parent = parent
    state.records = records
    state.currentIndex = currentIndex
    state.reported = true
    emitStack(state)
    attachWaiting()
  }

  fun stackDisposed(host: Any) = mutate {
    val state = stacks[host] ?: return@mutate
    state.parent = null
    state.records = emptyList()
    state.currentIndex = null
    state.reported = false
    releaseIfUnused(host, state)
    val old = tree.findNode(state.id) as? RouteStack ?: return@mutate
    val now = elapsedMillis()
    val transition =
      old.current?.let { from ->
        RouteTransition(nextSequence, now, state.id, from.toEntry(), null, Kind.Other)
      }
    transition?.let(::addTransition)
    emit(RouteEvent.StackRemoved(nextSequence, now, state.id, transition))
  }

  /**
   * Stages the content of the record with [recordKey] in the stack of [host]. [parent] is the
   * content that shows the stack.
   */
  fun stageRecordContent(
    host: Any,
    recordKey: String,
    screen: Screen,
    parent: ContentToken? = null,
  ): ContentToken =
    synchronized(lock) {
      val state = stackState(host)
      val nodeId = recordId(state.id, recordKey)
      val label = knownLabel(nodeId) ?: labelOf(screen)
      ContentToken(nodeId, label, host, parent, nextOrder++).also {
        staged += it
        state.tokens += it
      }
    }

  /**
   * Stages content that is nested under [parent], or that stands alone for a null [parent].
   * [source] is the screen of the content, or another object that the content belongs to.
   */
  fun stageContent(source: Any, parent: ContentToken?): ContentToken =
    synchronized(lock) {
      val nodeId = "c${++contentCount}"
      ContentToken(nodeId, labelOf(source), stackHost = null, parent, nextOrder++).also {
        staged += it
      }
    }

  fun markUnavailable(token: ContentToken) {
    synchronized(lock) { token.available = false }
  }

  /** The first composition of [token] was applied. */
  fun enter(token: ContentToken) = mutate {
    if (!staged.remove(token)) {
      return@mutate
    }
    token.entered = true
    val previous = published.put(token.nodeId, token)
    val replaces = token.inheritsNode || (previous != null && previous !== token)
    previous?.let(waiting::remove)
    if (replaces && isAttached(token)) {
      // A new listener for a record whose content stays composed, such as after the navigator
      // changed. The node keeps its state, unless another Circuit changed what is available.
      if (isAvailable(token) != token.available) {
        emitAttached(token, tree.findStackOfRecord(token.nodeId)?.id)
      }
      return@mutate
    }
    waiting += token
    attachWaiting()
  }

  /** [token] left the composition, or its first composition was abandoned. */
  fun dispose(token: ContentToken) = mutate {
    token.stackHost?.let { host ->
      stacks[host]?.let { state ->
        state.tokens -= token
        releaseIfUnused(host, state)
      }
    }
    if (staged.remove(token)) {
      addAbandoned(token)
      if (!token.inheritsNode) {
        return@mutate
      }
      // The token that this one was to replace is gone, so the node has no content.
    } else {
      waiting.remove(token)
      if (published[token.nodeId] !== token) {
        return@mutate
      }
      published.remove(token.nodeId)
      val successor = staged.firstOrNull { it.nodeId == token.nodeId }
      if (successor != null) {
        successor.inheritsNode = true
        return@mutate
      }
    }
    if (isAttached(token)) {
      emit(RouteEvent.ContentDetached(nextSequence, elapsedMillis(), token.nodeId))
    }
  }

  /**
   * Compose does not define the order in which it abandons the content of one composition, so the
   * list uses the order in which the screens started. A composition stops when a screen throws.
   * That screen is then the one that started last, or one that contains it. Those stay in the list
   * the longest.
   */
  private fun addAbandoned(token: ContentToken) {
    abandoned += Abandoned(token, AbandonedScreen(token.label, elapsedMillis()))
    abandoned.sortBy { it.token.order }
    if (abandoned.size > MAX_ABANDONED) {
      val last = abandoned.last().token
      val containers = generateSequence(last) { it.parent }.toSet()
      val unrelated = abandoned.indexOfFirst { it.token !in containers }
      // When every screen contains the last one, the outermost goes.
      abandoned.removeAt(unrelated.coerceAtLeast(0))
    }
  }

  private fun stackState(host: Any): StackState =
    stacks.getOrPut(host) { StackState("s${++stackCount}") }

  private fun releaseIfUnused(host: Any, state: StackState) {
    if (!state.reported && state.tokens.isEmpty()) {
      stacks.remove(host)
    }
  }

  /** Whether the node of the attached [token] shows available content. */
  private fun isAvailable(token: ContentToken): Boolean =
    when (val node = tree.findNode(token.nodeId)) {
      is RouteRecord -> node.composition != Composition.Unavailable
      is RouteContent -> node.available
      else -> token.available
    }

  /** Whether the tree holds a composed node for [token]. */
  private fun isAttached(token: ContentToken): Boolean {
    val node = tree.findNode(token.nodeId)
    return if (node is RouteRecord) {
      node.composition != Composition.NotComposed
    } else {
      node != null
    }
  }

  /** Emits a [RouteEvent.StackUpdated] for [state] if the tree does not show its state yet. */
  private fun emitStack(state: StackState) {
    if (!state.reported) {
      return
    }
    val old = tree.findNode(state.id) as? RouteStack
    val parentId = state.parent?.nodeId
    if (old == null && parentId != null && tree.findNode(parentId) == null) {
      // The content that this stack is nested in has not been attached. attachWaiting retries.
      return
    }
    val known = old?.children?.associateBy { it.id }.orEmpty()
    val entries =
      state.records.map { record ->
        val id = recordId(state.id, record.key)
        val label = (known[id] as? RouteRecord)?.screen ?: published[id]?.label ?: stagedLabel(id)
        RouteEntry(id, label ?: labelOf(record.screen))
      }
    val index = state.currentIndex?.takeIf { it in entries.indices }
    if (
      old != null && old.currentIndex == index && old.records.map { it.id } == entries.map { it.id }
    ) {
      return
    }
    val now = elapsedMillis()
    val transition =
      transitionKind(old, entries.map { it.id }, index)?.let { kind ->
        val from = old?.current?.toEntry()
        RouteTransition(nextSequence, now, state.id, from, index?.let(entries::get), kind)
      }
    transition?.let(::addTransition)
    emit(RouteEvent.StackUpdated(nextSequence, now, state.id, parentId, entries, index, transition))
  }

  /** Attaches every waiting token and stack that the tree can now hold, parents first. */
  private fun attachWaiting() {
    do {
      var progressed = false
      for (state in stacks.values) {
        if (state.reported && tree.findNode(state.id) == null) {
          emitStack(state)
          progressed = progressed || tree.findNode(state.id) != null
        }
      }
      val iterator = waiting.iterator()
      while (iterator.hasNext()) {
        val token = iterator.next()
        val parentId =
          if (token.stackHost != null) {
            // The record must be in its stack, as a record or as an outgoing record.
            (tree.findStackOfRecord(token.nodeId) ?: continue).id
          } else {
            token.parent?.nodeId?.also { if (tree.findNode(it) == null) continue }
          }
        iterator.remove()
        emitAttached(token, parentId)
        progressed = true
      }
    } while (progressed)
  }

  private fun emitAttached(token: ContentToken, parentId: String?) =
    emit(
      RouteEvent.ContentAttached(
        nextSequence,
        elapsedMillis(),
        token.nodeId,
        parentId,
        token.label,
        token.available,
      )
    )

  private fun emit(event: RouteEvent) {
    nextSequence++
    tree = tree.reduce(event)
    events.addLast(event)
    // Old events leave from the front only, through the reducer, so treeAfter() stays exact.
    while (events.size > maxEvents) {
      initial = initial.reduce(events.removeFirst())
      droppedEvents++
    }
    emissions?.add(Emission(event, tree))
  }

  private fun addTransition(transition: RouteTransition) {
    transitions.addLast(transition)
    while (transitions.size > maxTransitions) {
      transitions.removeFirst()
    }
  }

  private fun knownLabel(recordId: String): ScreenLabel? =
    (tree.findNode(recordId) as? RouteRecord)?.screen
      ?: published[recordId]?.label
      ?: stagedLabel(recordId)

  private fun stagedLabel(recordId: String): ScreenLabel? =
    staged.firstOrNull { it.nodeId == recordId }?.label

  private fun labelOf(source: Any): ScreenLabel =
    try {
      val label = if (source is Screen) policy.label(source) else policy.contentLabel(source)
      if (label === ScreenLabel.Hidden) {
        label
      } else {
        // Copy, so a policy cannot change a label after the tracer published it.
        ScreenLabel(label.name, label.attributes.toMap())
      }
    } catch (_: Exception) {
      ScreenLabel.Hidden
    }

  /**
   * A salted hash of the stack and the record key. The id is stable while the stack is mounted, so
   * a stack that is restored keeps its ids. The record key never leaves the process.
   */
  private fun recordId(stackId: String, recordKey: String): String {
    var hash = FNV_OFFSET xor salt
    for (char in stackId) {
      hash = (hash xor char.code.toLong()) * FNV_PRIME
    }
    hash = (hash xor SEPARATOR) * FNV_PRIME
    for (char in recordKey) {
      hash = (hash xor char.code.toLong()) * FNV_PRIME
    }
    return "r" + hash.toULong().toString(36)
  }

  /** Emissions of the mutation that is running. Null outside [mutate]. */
  private var emissions: MutableList<Emission>? = null

  /**
   * Runs [block] under the lock, publishes the tree, and then calls the listeners outside the lock.
   * A listener can call the tracer. Such a call nests, so its events reach listeners first.
   */
  private inline fun mutate(block: () -> Unit) {
    val emitted = ArrayList<Emission>(2)
    val toCall =
      synchronized(lock) {
        val outer = emissions
        emissions = emitted
        try {
          block()
        } finally {
          emissions = outer
        }
        if (emitted.isNotEmpty()) {
          // Last, so a collector that runs in place sees complete state.
          current.value = tree
        }
        listeners
      }
    for (emission in emitted) {
      for (registration in toCall) {
        registration.listener.onEvent(emission.event, emission.tree)
      }
    }
  }

  private companion object {
    const val MAX_ABANDONED = 4
    const val FNV_OFFSET = -0x340d631b7bdddcdbL
    const val FNV_PRIME = 0x100000001b3L
    const val SEPARATOR = 0x1fL
  }
}

private fun RouteRecord.toEntry(): RouteEntry = RouteEntry(id, screen)

/**
 * Describes the change of the path from the root record to the current record. Returns null when
 * the current record did not change. The first rule that matches wins.
 */
internal fun transitionKind(old: RouteStack?, newIds: List<String>, newIndex: Int?): Kind? {
  val oldIds = old?.records?.map { it.id }.orEmpty()
  val oldIndex = old?.currentIndex
  val oldCurrent = oldIndex?.let(oldIds::getOrNull)
  val newCurrent = newIndex?.let(newIds::getOrNull)
  if (oldCurrent == newCurrent) {
    return null
  }
  if (old == null) {
    return Kind.Initial
  }
  if (oldCurrent == null || newCurrent == null) {
    return Kind.Other
  }
  val oldPath = oldIds.take(oldIndex + 1)
  val newPath = newIds.take(newIndex + 1)
  return when {
    oldPath.first() != newPath.first() -> Kind.Reset
    oldIds == newIds ->
      if (newIndex < oldIndex) {
        Kind.Backward
      } else {
        Kind.Forward
      }
    newPath.size > oldPath.size && newPath.subList(0, oldPath.size) == oldPath -> Kind.Push
    oldPath.size > newPath.size && oldPath.subList(0, newPath.size) == newPath -> Kind.Pop
    else -> Kind.Replace
  }
}
