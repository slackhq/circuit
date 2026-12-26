// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(androidx.tracing.DelicateTracingApi::class)

package com.slack.circuitx.tracing

import androidx.tracing.AbstractTraceSink
import androidx.tracing.METADATA_TYPE_BOOLEAN
import androidx.tracing.METADATA_TYPE_DOUBLE
import androidx.tracing.METADATA_TYPE_LONG
import androidx.tracing.METADATA_TYPE_STRING
import androidx.tracing.PooledTracePacketArray
import androidx.tracing.TraceEvent
import androidx.tracing.Tracer
import androidx.tracing.wire.TraceDriver

internal data class RecordedTraceEvent(
  val type: Int,
  val name: String?,
  val category: String,
  val correlationId: Long?,
  val flowIds: List<Long>,
  val metadata: Map<String, Any>,
  val trackUuid: Long,
  val trackName: String?,
  val counterLongValue: Long?,
  val counterDoubleValue: Double?,
)

internal class RecordingTraceSink(private val onEvent: (RecordedTraceEvent) -> Unit = {}) :
  AbstractTraceSink() {
  private val lock = Any()
  private val recordedEvents = mutableListOf<RecordedTraceEvent>()
  private val trackNames = mutableMapOf<Long, String>()

  val events: List<RecordedTraceEvent>
    get() = synchronized(lock) { recordedEvents.toList() }

  override fun enqueue(pooledPacketArray: PooledTracePacketArray) {
    synchronized(lock) {
      pooledPacketArray.forEach { event ->
        event.trackDescriptor?.let { descriptor -> trackNames[descriptor.uuid] = descriptor.name }
        val recordedEvent =
          RecordedTraceEvent(
            type = event.type,
            name = event.name,
            category = event.primaryCategory,
            correlationId = event.correlationId,
            flowIds = event.flowIds.toList(),
            metadata = event.metadataSnapshot(),
            trackUuid = event.trackUuid,
            trackName = trackNames[event.trackUuid],
            counterLongValue = event.counterLongValue,
            counterDoubleValue = event.counterDoubleValue,
          )
        recordedEvents += recordedEvent
        onEvent(recordedEvent)
      }
    }
    pooledPacketArray.recycle()
  }

  override fun onDroppedTraceEvent() = error("The recording trace sink dropped an event")

  override fun flush() = Unit

  override fun close() = Unit

  fun clear() {
    synchronized(lock) { recordedEvents.clear() }
  }
}

internal class TraceDriverFixture(
  isCategoryEnabled: (String) -> Boolean = { true },
  onEvent: (RecordedTraceEvent) -> Unit = {},
) : AutoCloseable {
  val sink = RecordingTraceSink(onEvent)
  private val driver = TraceDriver(sink = sink, isCategoryEnabled = isCategoryEnabled)
  val tracer: Tracer
    get() = driver.tracer

  init {
    sink.clear()
  }

  /** Flushes the driver and returns the events recorded since the last [clear]. */
  fun events(): List<RecordedTraceEvent> {
    driver.flush()
    return sink.events.withoutDriverEvents()
  }

  /** Drops the events recorded so far. */
  fun clear() {
    driver.flush()
    sink.clear()
  }

  override fun close() {
    driver.close()
  }
}

private fun TraceEvent.metadataSnapshot(): Map<String, Any> = buildMap {
  repeat(lastMetadataEntryIndex + 1) {
    val entry = metadataEntries[it]
    val name = checkNotNull(entry.name)
    val value: Any =
      when (entry.type) {
        METADATA_TYPE_BOOLEAN -> entry.booleanValue
        METADATA_TYPE_LONG -> entry.longValue
        METADATA_TYPE_DOUBLE -> entry.doubleValue
        METADATA_TYPE_STRING -> entry.stringValue
        else -> error("Unknown metadata type ${entry.type} for $name")
      }
    put(name, value)
  }
}

internal const val TRACE_EVENT_UNDEFINED = 0
internal const val TRACE_EVENT_BEGIN = 1
internal const val TRACE_EVENT_END = 2
internal const val TRACE_EVENT_INSTANT = 3

private const val DRIVER_CATEGORY = "androidx.tracing"

/**
 * Returns every section and instant as the path of section names that enclose it, such as
 * `Circuit.content Home > Circuit.present Child`. An unbalanced or misnested section fails here.
 */
internal fun List<RecordedTraceEvent>.paths(): List<String> {
  val openSections = mutableMapOf<Long, ArrayDeque<String>>()
  val paths = mutableListOf<String>()
  for (event in this) {
    val stack = openSections.getOrPut(event.trackUuid) { ArrayDeque() }
    when (event.type) {
      TRACE_EVENT_BEGIN -> {
        stack.addLast(checkNotNull(event.name))
        paths += stack.joinToString(" > ")
      }
      TRACE_EVENT_END -> {
        check(stack.isNotEmpty()) { "A section ended that never began" }
        stack.removeLast()
      }
      TRACE_EVENT_INSTANT -> paths += (stack + checkNotNull(event.name)).joinToString(" > ")
    }
  }
  check(openSections.values.all { it.isEmpty() }) { "Sections left open: $openSections" }
  return paths
}

/**
 * Drops the events that the driver adds itself, which are track descriptors and the sections that
 * trace its flushes. An end event has no category, so each one is matched to its begin event.
 */
private fun List<RecordedTraceEvent>.withoutDriverEvents(): List<RecordedTraceEvent> {
  val openSections = mutableMapOf<Long, ArrayDeque<Boolean>>()
  return filter { event ->
    val stack = openSections.getOrPut(event.trackUuid) { ArrayDeque() }
    when (event.type) {
      TRACE_EVENT_UNDEFINED -> false
      TRACE_EVENT_BEGIN -> (event.category != DRIVER_CATEGORY).also(stack::addLast)
      TRACE_EVENT_END -> stack.removeLastOrNull() ?: true
      else -> event.category != DRIVER_CATEGORY
    }
  }
}

/** Returns the events that begin a section with [name]. */
internal fun List<RecordedTraceEvent>.sections(name: String): List<RecordedTraceEvent> = filter {
  it.type == TRACE_EVENT_BEGIN && it.name == name
}

/** Returns the instants with [name]. */
internal fun List<RecordedTraceEvent>.instants(name: String): List<RecordedTraceEvent> = filter {
  it.type == TRACE_EVENT_INSTANT && it.name == name
}
