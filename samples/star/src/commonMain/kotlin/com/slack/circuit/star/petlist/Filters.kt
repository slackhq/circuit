// Copyright (C) 2024 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.star.petlist

import androidx.compose.ui.graphics.Color
import com.slack.circuit.overlay.OverlayHost
import com.slack.circuit.star.db.Gender
import com.slack.circuit.star.db.Size
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable

@Parcelize
@Serializable
class Filters(
  val genders: Set<Gender> = Gender.entries.toSet(),
  val sizes: Set<Size> = Size.entries.toSet(),
)

/** Indirection for showing filters in the pet list screen. */
expect suspend fun OverlayHost.updateFilters(
  currentFilters: Filters,
  sheetBackgroundColor: Color = Color.Unspecified,
): Filters
