// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.staticCompositionLocalOf
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.navigation.NavStack

/**
 * The navigation record that hosts this [CircuitContext], or null for [CircuitContent] outside
 * [NavigableCircuitContent].
 *
 * Content nested in a record's content reports the same record. The record is owned by the
 * navigation host. Use it to identify the content and do not retain it past the content's lifetime.
 */
@InternalCircuitApi
public val CircuitContext.navStackRecord: NavStack.Record?
  get() = tag<NavStackRecordTag>()?.record

/** Holds the record as a [CircuitContext] tag under a key that other tags cannot collide with. */
internal class NavStackRecordTag(val record: NavStack.Record)

/** The record whose content is composing. A record never changes for a given content subtree. */
internal val LocalNavStackRecord = staticCompositionLocalOf<NavStack.Record?> { null }
