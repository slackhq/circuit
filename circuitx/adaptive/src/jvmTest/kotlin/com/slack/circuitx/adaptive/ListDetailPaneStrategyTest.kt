// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.adaptive

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.navigation.navStackListOf
import com.slack.circuit.runtime.screen.Screen
import kotlin.test.Test

class ListDetailPaneStrategyTest {
  private data object Home : Screen

  private data object ListScreen : Screen

  private data object Plain : Screen

  /** A screen that needs the whole window. */
  private data object Map : PaneScreen {
    override val paneStyle: PaneStyle
      get() = PaneStyle.FullWindow
  }

  /** A list that opens over other screens. */
  private data object Inbox : PaneScreen {
    override val paneStyle: PaneStyle
      get() = PaneStyle.List
  }

  private data class Detail(val id: Int) : PaneScreen {
    override val paneStyle: PaneStyle
      get() = PaneStyle.ListDetail
  }

  private data class Supporting(val id: Int) : PaneScreen {
    override val paneStyle: PaneStyle
      get() = PaneStyle.Supporting
  }

  private data class Extra(val id: Int) : PaneScreen {
    override val paneStyle: PaneStyle
      get() = PaneStyle.Extra
  }

  private data class Arg(override val screen: Screen) : NavArgument {
    override val key: String
      get() = screen.toString()
  }

  private val phone = DpSize(411.dp, 900.dp)
  private val portraitTablet = DpSize(744.dp, 1133.dp)
  private val foldOpen = DpSize(851.dp, 882.dp)
  private val desktop = DpSize(1100.dp, 800.dp)
  /** Wide enough for three panes. */
  private val large = DpSize(1400.dp, 900.dp)

  private val strategy = ListDetailPaneStrategy()

  /** The start pane width of a scene with a computed split. */
  private val PaneScene.fixedWidth: Dp
    get() = (split as PaneSplit.Fixed).primaryWidth

  /** A stack of [screens], top first. */
  private fun stack(vararg screens: Screen): NavStackList<Arg> {
    return checkNotNull(navStackListOf(screens.map(::Arg)))
  }

  private fun scene(size: DpSize, vararg screens: Screen, hinge: DpRect? = null): PaneScene? {
    return strategy.scene(PaneWindow(size, listOfNotNull(hinge)), stack(*screens))
  }

  @Test
  fun phoneAndMediumWindowsShowOneRecord() {
    assertThat(scene(phone, Detail(1), Home)).isNull()
    assertThat(scene(portraitTablet, Detail(1), Home)).isNull()
  }

  @Test
  fun wideWindowPutsTheRootBesideADetail() {
    val scene = scene(desktop, Detail(1), Home)
    assertThat(scene).isNotNull()
    assertThat(scene!!.primaryKey).isEqualTo(Arg(Home).key)
    assertThat(scene.fixedWidth).isEqualTo(360.dp)
  }

  @Test
  fun listPaneTakesThePreferredPaneWidthOfTheWindow() {
    assertThat(scene(foldOpen, Detail(1), Home)!!.fixedWidth).isEqualTo(360.dp)
    // Material gives wider panes from the large width class
    assertThat(scene(large, Detail(1), Home)!!.fixedWidth).isEqualTo(412.dp)
    val custom = ListDetailPaneStrategy(listPaneWidth = { 300.dp })
    assertThat(custom.scene(PaneWindow(desktop), stack(Detail(1), Home))!!.fixedWidth)
      .isEqualTo(300.dp)
  }

  @Test
  fun listPaneCanSizeItself() {
    val selfSized = ListDetailPaneStrategy(listPaneSizesItself = true)
    fun split(vararg screens: Screen): PaneSplit {
      return selfSized.scene(PaneWindow(desktop), stack(*screens))!!.split
    }
    assertThat(split(Detail(1), Home)).isEqualTo(PaneSplit.PrimaryWraps())
    assertThat(split(Home)).isEqualTo(PaneSplit.PrimaryWraps())
    // The end pane is the narrow one for a supporting screen, so it keeps its set width
    assertThat(split(Supporting(1), Home)).isEqualTo(PaneSplit.EndFixed(360.dp))
  }

  @Test
  fun supportingPaneLeavesMostOfTheWidthToThePrimary() {
    // The end pane takes the preferred pane width.
    assertThat(scene(desktop, Supporting(1), Home)!!.split).isEqualTo(PaneSplit.EndFixed(360.dp))
    val custom = ListDetailPaneStrategy(supportingPaneWidth = { 320.dp })
    assertThat(custom.scene(PaneWindow(desktop), stack(Supporting(1), Home))!!.split)
      .isEqualTo(PaneSplit.EndFixed(320.dp))
  }

  @Test
  fun listAboveTheRootKeepsThePanes() {
    // Before a pick, so the list can show a placeholder
    assertThat(scene(desktop, Inbox, Home)!!.primaryKey).isEqualTo(Arg(Inbox).key)
    assertThat(scene(desktop, Detail(1), Inbox, Home)!!.primaryKey).isEqualTo(Arg(Inbox).key)
    // A list opened from a detail starts its own panes
    assertThat(scene(desktop, Inbox, Detail(1), Home)!!.primaryKey).isEqualTo(Arg(Inbox).key)
  }

  @Test
  fun rootCanBeLeftOutOfThePanes() {
    val listsAreMarked = ListDetailPaneStrategy(rootIsList = false)
    val window = PaneWindow(desktop)
    assertThat(listsAreMarked.scene(window, stack(Home))).isNull()
    assertThat(listsAreMarked.scene(window, stack(Inbox))).isNotNull()
    // A detail still opens beside the root
    assertThat(listsAreMarked.scene(window, stack(Detail(1), Home))).isNotNull()
  }

  @Test
  fun rootAloneKeepsThePanes() {
    val scene = scene(desktop, Home)
    assertThat(scene!!.primaryKey).isEqualTo(Arg(Home).key)
    assertThat(scene.fixedWidth).isEqualTo(360.dp)
  }

  @Test
  fun screenWithoutAStyleStaysWithTheScreenItOpenedFrom() {
    assertThat(scene(desktop, Plain, Home)).isNull()
    // Above a detail, it was opened from the detail and stays in that pane
    val overDetail = scene(desktop, Plain, Detail(1), Home)
    assertThat(overDetail!!.primaryKey).isEqualTo(Arg(Home).key)
    assertThat(overDetail.fixedWidth).isEqualTo(360.dp)
    // Also between two details
    assertThat(scene(desktop, Detail(2), Plain, Detail(1), Home)!!.primaryKey)
      .isEqualTo(Arg(Home).key)
    // Below the lowest detail, it is the screen that the detail opened from
    assertThat(scene(desktop, Plain, Detail(1), ListScreen, Home)!!.primaryKey)
      .isEqualTo(Arg(ListScreen).key)
  }

  @Test
  fun screensAboveADetailStayInTheEndPane() {
    val scene = scene(desktop, Detail(2), Detail(1), Home)
    assertThat(scene!!.primaryKey).isEqualTo(Arg(Home).key)
  }

  @Test
  fun recordBelowTheTopmostRunTakesTheStartPane() {
    val scene = scene(desktop, Detail(1), ListScreen, Home)
    assertThat(scene!!.primaryKey).isEqualTo(Arg(ListScreen).key)
  }

  @Test
  fun bottomOfTheRunPicksTheStyle() {
    val scene = scene(desktop, Detail(1), Supporting(1), Home)
    assertThat(scene!!.split).isEqualTo(PaneSplit.EndFixed(360.dp))
  }

  @Test
  fun rootWithAStyleStillTakesTheStartPane() {
    val scene = scene(desktop, Detail(2), Detail(1))
    assertThat(scene!!.primaryKey).isEqualTo(Arg(Detail(1)).key)
  }

  @Test
  fun lookupReplacesTheMarker() {
    val lookup =
      ListDetailPaneStrategy(paneStyle = { if (it == Plain) PaneStyle.Supporting else null })
    val window = PaneWindow(desktop)
    assertThat(lookup.scene(window, stack(Plain, Home))!!.primaryKey).isEqualTo(Arg(Home).key)
    assertThat(lookup.scene(window, stack(Detail(1), Home))).isNull()
  }

  @Test
  fun hingeWithRoomOnBothSidesSplitsThePanes() {
    val hinge = DpRect(420.dp, 0.dp, 431.dp, 882.dp)
    assertThat(scene(foldOpen, Detail(1), Home, hinge = hinge)!!.split).isEqualTo(PaneSplit.AtHinge)
  }

  @Test
  fun hingeTooCloseToAnEdgeIsIgnored() {
    val hinge = DpRect(200.dp, 0.dp, 211.dp, 882.dp)
    val guarded = ListDetailPaneStrategy(minHingePaneWidth = 280.dp)
    val window = PaneWindow(foldOpen, listOf(hinge))
    assertThat(guarded.scene(window, stack(Detail(1), Home))!!.split)
      .isInstanceOf<PaneSplit.Fixed>()
  }

  @Test
  fun windowWithAHingeNeverGetsThreePanes() {
    // Too close to the edge to split at, and still in the way of a middle pane
    val hinge = DpRect(200.dp, 0.dp, 211.dp, 900.dp)
    val guarded = ListDetailPaneStrategy(minHingePaneWidth = 280.dp)
    val window = PaneWindow(large, listOf(hinge))
    assertThat(window.maxPanes).isEqualTo(3)
    assertThat(guarded.scene(window, stack(Extra(1), Detail(1), Home))!!.secondaryKey).isNull()
  }

  @Test
  fun windowDecidesHowManyPanesFit() {
    val base = PaneWindow(portraitTablet)
    assertThat(base.maxPanes).isEqualTo(1)
    val twoPanes =
      PaneWindow(
        size = base.size,
        sizeClass = base.sizeClass,
        separatingHinges = emptyList(),
        maxPanes = 2,
        preferredPaneWidth = base.preferredPaneWidth,
      )
    assertThat(strategy.scene(twoPanes, stack(Detail(1), Home))).isNotNull()
  }

  @Test
  fun paneWidthsCanFollowTheWidthThatThePanesShare() {
    val fractions =
      ListDetailPaneStrategy(
        listPaneWidth = { (it.size.width * 0.4f).coerceIn(280.dp, 400.dp) },
        supportingPaneWidth = { (it.size.width * 0.33f).coerceIn(320.dp, 400.dp) },
      )
    // An open fold with a 96dp rail outside the decoration
    val besideRail = PaneWindow(DpSize(755.dp, 882.dp), windowSize = foldOpen)
    assertThat(fractions.scene(besideRail, stack(Detail(1), Home))!!.fixedWidth).isEqualTo(302.dp)
    // The bounds apply at both ends
    assertThat(fractions.scene(PaneWindow(large), stack(Detail(1), Home))!!.fixedWidth)
      .isEqualTo(400.dp)
    assertThat(fractions.scene(besideRail, stack(Supporting(1), Home))!!.split)
      .isEqualTo(PaneSplit.EndFixed(320.dp))
  }

  @Test
  fun windowSizeDecidesTheSplitForADecorationBesideNavigation() {
    // A 900dp window with a 96dp rail outside the decoration
    val decoration = DpSize(804.dp, 700.dp)
    assertThat(strategy.scene(PaneWindow(decoration), stack(Detail(1), Home))).isNull()
    val window = PaneWindow(decoration, windowSize = DpSize(900.dp, 700.dp))
    assertThat(window.size).isEqualTo(decoration)
    assertThat(strategy.scene(window, stack(Detail(1), Home))).isNotNull()
    // A bottom bar outside the decoration does not fail the height check
    val aboveBar = PaneWindow(DpSize(900.dp, 420.dp), windowSize = DpSize(900.dp, 500.dp))
    assertThat(strategy.scene(aboveBar, stack(Detail(1), Home))).isNotNull()
  }

  @Test
  fun appCanSplitFromANarrowerWidth() {
    fun splits(width: Int, height: Int, minSplitWidth: Dp = 700.dp): Boolean {
      val window = PaneWindow(DpSize(width.dp, height.dp), minSplitWidth = minSplitWidth)
      return strategy.scene(window, stack(Detail(1), Home)) != null
    }
    // An iPad mini and an iPad Air in portrait
    assertThat(splits(744, 1133)).isEqualTo(true)
    assertThat(splits(820, 1180)).isEqualTo(true)
    // The threshold itself
    assertThat(splits(700, 900)).isEqualTo(true)
    assertThat(splits(699, 900)).isEqualTo(false)
    // A fold held open in portrait, and a phone
    assertThat(splits(669, 951)).isEqualTo(false)
    assertThat(splits(411, 900)).isEqualTo(false)
    // Wide enough, but below the medium height
    assertThat(splits(800, 479)).isEqualTo(false)
    // The default threshold keeps an iPad mini in portrait in one pane
    assertThat(PaneWindow(DpSize(744.dp, 1133.dp)).maxPanes).isEqualTo(1)
    assertThat(splits(744, 1133, minSplitWidth = 840.dp)).isEqualTo(false)
    // A wider window keeps Material's pane count and pane width
    val large = PaneWindow(DpSize(1300.dp, 900.dp), minSplitWidth = 700.dp)
    assertThat(large.maxPanes).isEqualTo(3)
    assertThat(large.preferredPaneWidth)
      .isEqualTo(PaneWindow(DpSize(1300.dp, 900.dp)).preferredPaneWidth)
  }

  @Test
  fun defaultSplitWidthMatchesMaterialGuidance() {
    for (width in listOf(699, 700, 839, 840, 1199, 1200)) {
      val size = DpSize(width.dp, 900.dp)
      assertThat(PaneWindow(size).maxPanes)
        .isEqualTo(PaneWindow(size, minSplitWidth = 840.dp).maxPanes)
    }
    assertThat(PaneWindow(DpSize(839.dp, 900.dp)).maxPanes).isEqualTo(1)
    assertThat(PaneWindow(DpSize(840.dp, 900.dp)).maxPanes).isEqualTo(2)
  }

  @Test
  fun narrowerSplitWidthKeepsTheHingeSplit() {
    // An open fold with a hinge in the middle, wider than the custom threshold
    val size = DpSize(760.dp, 882.dp)
    val hinge = DpRect(375.dp, 0.dp, 385.dp, 882.dp)
    val window = PaneWindow(size, listOf(hinge), minSplitWidth = 700.dp)
    assertThat(window.maxPanes).isEqualTo(2)
    assertThat(strategy.scene(window, stack(Detail(1), Home))!!.split).isEqualTo(PaneSplit.AtHinge)
    // Below the threshold the hinge does not split, as with the default
    val narrow = PaneWindow(DpSize(673.dp, 841.dp), listOf(hinge), minSplitWidth = 700.dp)
    assertThat(strategy.scene(narrow, stack(Detail(1), Home))).isNull()
  }

  @Test
  fun fullWindowScreenShowsAlone() {
    assertThat(scene(desktop, Map, Home)).isNull()
    assertThat(scene(desktop, Map, Detail(1), Home)).isNull()
    // A screen that it opens also has the window, as nothing can show beside it
    assertThat(scene(desktop, Plain, Map, Detail(1), Home)).isNull()
    // A detail above it opens beside it
    assertThat(scene(desktop, Detail(2), Map, Detail(1), Home)!!.primaryKey).isEqualTo(Arg(Map).key)
  }

  @Test
  fun shortWindowsShowOneRecord() {
    val landscapePhone = PaneWindow(DpSize(900.dp, 400.dp))
    assertThat(strategy.scene(landscapePhone, stack(Detail(1), Home))).isNull()
    val anyHeight = ListDetailPaneStrategy(minHeightDp = 0)
    assertThat(anyHeight.scene(landscapePhone, stack(Detail(1), Home))).isNotNull()
  }

  @Test
  fun extraScreenOpensAThirdPaneOnALargeWindow() {
    val scene = scene(large, Extra(1), Detail(1), Home)!!
    assertThat(scene.primaryKey).isEqualTo(Arg(Home).key)
    assertThat(scene.secondaryKey).isEqualTo(Arg(Detail(1)).key)
    assertThat(scene.endPaneWidth).isEqualTo(412.dp)
  }

  @Test
  fun extraScreenStacksWhenTheWindowFitsTwoPanes() {
    val scene = scene(desktop, Extra(1), Detail(1), Home)!!
    assertThat(scene.primaryKey).isEqualTo(Arg(Home).key)
    assertThat(scene.secondaryKey).isNull()
    val hinge = DpRect(690.dp, 0.dp, 710.dp, 900.dp)
    assertThat(scene(large, Extra(1), Detail(1), Home, hinge = hinge)!!.secondaryKey).isNull()
  }

  @Test
  fun recordBelowTheLowestExtraTakesTheMiddlePane() {
    val scene = scene(large, Extra(2), Extra(1), Detail(2), Detail(1), Home)!!
    assertThat(scene.secondaryKey).isEqualTo(Arg(Detail(2)).key)
  }

  @Test
  fun extraScreenNeedsADetailBelowIt() {
    // Directly above the root, it is the detail
    assertThat(scene(large, Extra(1), Home)!!.secondaryKey).isNull()
    // A supporting pane keeps two panes
    assertThat(scene(large, Extra(1), Supporting(1), Home)!!.secondaryKey).isNull()
  }
}
