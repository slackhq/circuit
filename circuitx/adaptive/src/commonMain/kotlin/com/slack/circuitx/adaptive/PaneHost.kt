// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.adaptive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import com.slack.circuit.runtime.screen.Screen

/** Where a record renders. Screens read it to adapt back buttons and shared elements. */
@ExperimentalCircuitAdaptiveApi
public enum class PaneRole {
  /** The only visible screen, as on phones. */
  Single,

  /**
   * The screen in the start pane. It has the full width while nothing is open beside it and no
   * placeholder is set. Read [PaneState.isSplit] to tell the two apart.
   */
  Primary,

  /**
   * The screen opened from the primary screen. It is the bottom screen of the end pane with two
   * panes, and it takes the middle pane with three.
   */
  DetailRoot,

  /**
   * A screen pushed over the detail. It is in the end pane with two panes, and in the middle pane
   * or hidden below it with three.
   */
  DetailStacked,

  /** The bottom screen of the third pane, opened from a detail. */
  ExtraRoot,

  /** A screen pushed over another screen in the third pane. */
  ExtraStacked,
}

/**
 * A pane of a [PaneNavDecoration]. The decoration passes it to its pane container, which draws app
 * chrome for that pane, like a floating toolbar over the list.
 */
@ExperimentalCircuitAdaptiveApi
public enum class PanePosition {
  /** The whole decoration, while one record fills the window. */
  Single,

  /** The pane of the primary record. It has the full width while nothing shows beside it. */
  Start,

  /** The pane between the other two, with three panes. */
  Middle,

  /**
   * The pane of the records opened from the primary record. It stays composed off screen while
   * nothing shows in it, so read [PaneState.paneCount] before drawing chrome for it.
   */
  End,
}

/**
 * The layout that a [PaneNavDecoration] chose for the composition that reads it.
 *
 * Screens read it from [LocalPaneState] to draw for the layout they are in, like a tab host that
 * shows a navigation rail while the window is split. The value is ready in the first frame and in
 * the same frame as a window resize.
 */
@ExperimentalCircuitAdaptiveApi
@Immutable
public class PaneState(
  /** The scene of this composition, or null while one record fills the window. */
  public val scene: PaneScene?,
  /** The screen at the bottom of the end pane. Lists use it to highlight the open item. */
  public val detailRoot: Screen?,
  /**
   * The decoration measures the start pane with a minimum width of zero and uses the width its
   * content asks for. It is true for a [PaneSplit.PrimaryWraps] scene while the end pane shows. The
   * screen in the start pane must then choose its own width.
   */
  public val primarySizesItself: Boolean = false,
  /**
   * The width for a pane that does not take the remaining width, from [PaneWindow]. A start pane
   * that sizes itself can give it to its list. It is [Dp.Unspecified] outside a decoration.
   */
  public val preferredPaneWidth: Dp = Dp.Unspecified,
  /**
   * How many panes the window shows now. It is 1 for a [scene] whose start pane has the full width,
   * because nothing is open beside it and no placeholder is set.
   */
  public val paneCount: Int = 1,
) {
  /** The window shows more than one pane. */
  public val isSplit: Boolean
    get() = paneCount > 1

  override fun equals(other: Any?): Boolean {
    return other is PaneState &&
      scene == other.scene &&
      detailRoot == other.detailRoot &&
      primarySizesItself == other.primarySizesItself &&
      preferredPaneWidth == other.preferredPaneWidth &&
      paneCount == other.paneCount
  }

  override fun hashCode(): Int {
    var result = scene.hashCode()
    result = 31 * result + detailRoot.hashCode()
    result = 31 * result + primarySizesItself.hashCode()
    result = 31 * result + preferredPaneWidth.hashCode()
    result = 31 * result + paneCount
    return result
  }

  override fun toString(): String {
    return "PaneState(scene=$scene, detailRoot=$detailRoot, " +
      "primarySizesItself=$primarySizesItself, preferredPaneWidth=$preferredPaneWidth, " +
      "paneCount=$paneCount)"
  }

  public companion object {
    /** One record fills the window. */
    public val Single: PaneState = PaneState(scene = null, detailRoot = null)
  }
}

/**
 * The [PaneState] of the nearest [PaneNavDecoration]. It is [PaneState.Single] outside one.
 *
 * Code outside composition, like a [PaneReplaceInterceptor], reads [PaneHost] for the same values.
 */
@ExperimentalCircuitAdaptiveApi
public val LocalPaneState: ProvidableCompositionLocal<PaneState> = compositionLocalOf {
  PaneState.Single
}

/**
 * State that a [PaneNavDecoration] shares with [PaneReplaceInterceptor] and with the screens it
 * shows.
 *
 * The decoration writes the layout it chose after each composition, so [scene] and [detailRoot] are
 * one composition behind for a screen that reads them while it composes. Screens read
 * [LocalPaneState] for those. The primary screen sets [placeholder] here to reserve the end pane.
 */
@ExperimentalCircuitAdaptiveApi
@Stable
public class PaneHost {
  /** The scene from the last composition, or null while one record fills the window. */
  public var scene: PaneScene? by mutableStateOf(null)
    internal set

  /** The screen at the bottom of the end pane. Lists use it to highlight the open item. */
  public var detailRoot: Screen? by mutableStateOf(null)
    internal set

  /**
   * Reserves the end pane and draws it while no record is open there. It takes priority over
   * [PaneScene.placeholder]. Null uses the placeholder of the scene. [NoPlaceholder] gives the
   * start pane the full width, also when the scene has a placeholder.
   *
   * A screen that switches content, like a tab host, should set this in the same event that
   * switches the content. The next frame then lays out at the final widths.
   */
  public var placeholder: (@Composable () -> Unit)? by mutableStateOf(null)

  /**
   * How many panes the window showed in the last composition. It is 1 for a [scene] whose start
   * pane has the full width.
   */
  public var paneCount: Int by mutableIntStateOf(1)
    internal set

  /** The window shows more than one pane. */
  public val isSplit: Boolean
    get() = paneCount > 1

  /**
   * The split that the user chose with the drag handle of the decoration, or null to use the split
   * of the scene. The decoration writes it during a drag. It applies while the scene has a split of
   * the same type, so a dragged list width does not carry over to a supporting pane.
   *
   * Set it to null to return to the split of the scene. To keep it across process death, save and
   * restore it in the app.
   */
  public var draggedSplit: PaneSplit? by mutableStateOf(null)

  /**
   * The pane of the record whose navigator is making the current call, from the layout of the last
   * composition. An interceptor reads it to tell a navigation from the list apart from one from the
   * detail beside it. It is null outside such a call, like for system back or a navigator that
   * belongs to no record.
   */
  public var navigatingPane: PanePosition? = null
    internal set

  /**
   * The strategy and the window of the last composition. [PaneReplaceInterceptor] asks this
   * strategy for the scene of the stack it is called with, so it never works from the scene of an
   * older stack. Both are null before the first composition.
   */
  internal var strategy: PaneStrategy? by mutableStateOf(null)
  internal var window: PaneWindow? by mutableStateOf(null)

  public companion object {
    /**
     * A [placeholder] value that reserves nothing. Set it to give the start pane the full width
     * while no record is open beside it, in place of the placeholder of the scene.
     */
    public val NoPlaceholder: @Composable () -> Unit = {}
  }
}

/** The [PaneHost] of the nearest [PaneNavDecoration], or null outside one. */
@ExperimentalCircuitAdaptiveApi
public val LocalPaneHost: ProvidableCompositionLocal<PaneHost?> = staticCompositionLocalOf { null }

/** The [PaneRole] of the current record. It is [PaneRole.Single] outside a [PaneNavDecoration]. */
@ExperimentalCircuitAdaptiveApi
public val LocalPaneRole: ProvidableCompositionLocal<PaneRole> = compositionLocalOf {
  PaneRole.Single
}
