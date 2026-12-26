// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.overlays

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.slack.circuit.overlay.ContentWithOverlays
import com.slack.circuit.overlay.LocalOverlayHost
import com.slack.circuit.overlay.OverlayNavigator
import com.slack.circuit.overlay.rememberOverlayHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Tests how each form of [BottomSheetOverlay] returns its result to the caller of `show()`. */
@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class BottomSheetOverlayTest {

  /** Every result returned from `show()`. */
  private val results = mutableListOf<String>()

  /** Receives back events inside the sheet, which has its own window. */
  private var backDispatcher: NavigationEventDispatcher? = null

  /** The navigator given to the content of the current sheet. */
  private var sheetNavigator: OverlayNavigator<String>? = null

  @Test
  fun finishFromContentReturnsTheResult() = runComposeUiTest {
    showSheet(notDismissible())
    finishFromContent()
    awaitResult(FINISHED)
  }

  @Test
  fun userCannotDismissWithoutOnDismiss() = runComposeUiTest {
    showSheet(notDismissible())
    for (dismiss in listOf(::tapOutside, ::swipeSheetDown, ::pressBack)) {
      dismiss(this)
      waitForIdle()
      assertEquals(emptyList(), results)
      onNodeWithTag(CONTENT).assertIsDisplayed()
    }
    // The rejected gestures leave the sheet able to finish
    finishFromContent()
    awaitResult(FINISHED)
  }

  @Test fun tapOutsideWhileFinishingKeepsTheResult() = dismissWhileFinishing(::tapOutside)

  @Test fun swipeWhileFinishingKeepsTheResult() = dismissWhileFinishing(::swipeSheetDown)

  @Test fun backWhileFinishingKeepsTheResult() = dismissWhileFinishing(::pressBack)

  @Test fun finishTwiceReturnsTheResult() = dismissWhileFinishing(::finishDirectly)

  @Test fun dragUpWhileFinishingDoesNotReopenTheSheet() = dismissWhileFinishing(::dragSheetUp)

  @Test
  fun finishWhileTheUserHoldsTheSheetReturnsTheResult() {
    for (overlay in listOf(notDismissible(), dismissible())) {
      results.clear()
      runComposeUiTest {
        showSheet(overlay)
        onNodeWithTag(CONTENT).performTouchInput {
          down(center)
          repeat(5) { moveBy(Offset(0f, 10f)) }
        }
        finishDirectly(this)
        waitForIdle()
        awaitResult(FINISHED)
      }
    }
  }

  @Test
  fun finishFromDismissibleContentReturnsTheResult() = runComposeUiTest {
    showSheet(dismissible())
    finishFromContent()
    awaitResult(FINISHED)
  }

  @Test
  fun finishBeforeTheSheetOpensReturnsTheResult() = runComposeUiTest {
    setOverlay(notDismissible(finishImmediately = true))
    awaitResult(FINISHED)
  }

  @Test
  fun finishBeforeTheDismissibleSheetOpensReturnsTheResult() = runComposeUiTest {
    setOverlay(dismissible(finishImmediately = true))
    awaitResult(FINISHED)
  }

  @Test fun finishWhileTheSheetOpensReturnsTheResult() = finishWhileOpening(notDismissible())

  @Test
  fun finishWhileTheDismissibleSheetOpensReturnsTheResult() = finishWhileOpening(dismissible())

  @Test
  fun tapOutsideReturnsTheOnDismissResult() = runComposeUiTest {
    showSheet(dismissible())
    tapOutside(this)
    awaitResult(DISMISSED)
  }

  @Test
  fun swipeReturnsTheOnDismissResult() = runComposeUiTest {
    showSheet(dismissible())
    swipeSheetDown(this)
    awaitResult(DISMISSED)
  }

  @Test
  fun backReturnsTheOnDismissResult() = runComposeUiTest {
    showSheet(dismissible())
    pressBack(this)
    awaitResult(DISMISSED)
  }

  /** Finishes [overlay] part way through its opening animation. */
  private fun finishWhileOpening(overlay: BottomSheetOverlay<Unit, String>) = runComposeUiTest {
    mainClock.autoAdvance = false
    setOverlay(overlay)
    mainClock.advanceTimeBy(100)
    val openingTop = contentTop()
    mainClock.advanceTimeByFrame()
    assertTrue(contentTop() < openingTop, "The sheet should still be opening")
    finishDirectly(this)
    mainClock.autoAdvance = true
    awaitResult(FINISHED)
  }

  /** Runs [dismiss] part way through the closing animation that a finish starts, for both forms. */
  private fun dismissWhileFinishing(dismiss: (ComposeUiTest) -> Unit) {
    for (overlay in listOf(notDismissible(), dismissible())) {
      results.clear()
      runComposeUiTest {
        showSheet(overlay)
        mainClock.autoAdvance = false
        finishFromContent()
        // Early enough that a gesture on the top of the content still lands on the sheet
        mainClock.advanceTimeBy(32)
        assertEquals(emptyList(), results, "The sheet should still be closing")
        onNodeWithTag(CONTENT).assertIsDisplayed()
        dismiss(this)
        mainClock.autoAdvance = true
        awaitResult(FINISHED)
      }
    }
  }

  /** A sheet that only its content can finish. */
  private fun notDismissible(finishImmediately: Boolean = false) =
    BottomSheetOverlay<Unit, String>(model = Unit) { _, navigator ->
      SheetContent(navigator, finishImmediately)
    }

  /** A sheet that the user can also dismiss. */
  private fun dismissible(finishImmediately: Boolean = false) =
    BottomSheetOverlay<Unit, String>(model = Unit, onDismiss = { DISMISSED }) { _, navigator ->
      SheetContent(navigator, finishImmediately)
    }

  /** Content that finishes the sheet when clicked, or as soon as it composes. */
  @Composable
  private fun SheetContent(navigator: OverlayNavigator<String>, finishImmediately: Boolean) {
    sheetNavigator = navigator
    if (finishImmediately) {
      LaunchedEffect(Unit) { navigator.finish(FINISHED) }
    }
    backDispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    Box(
      Modifier.testTag(CONTENT).fillMaxWidth().height(400.dp).clickable {
        navigator.finish(FINISHED)
      }
    )
  }

  /** Sets content that shows [overlay] and records its result. */
  private fun ComposeUiTest.setOverlay(overlay: BottomSheetOverlay<Unit, String>) {
    setContent {
      ContentWithOverlays(overlayHost = rememberOverlayHost()) {
        val overlayHost = LocalOverlayHost.current
        LaunchedEffect(overlay) { results += overlayHost.show(overlay) }
      }
    }
  }

  private fun ComposeUiTest.contentTop(): Float =
    onNodeWithTag(CONTENT).fetchSemanticsNode().positionInRoot.y

  /** Shows [overlay] and waits until its sheet is open. */
  private fun ComposeUiTest.showSheet(overlay: BottomSheetOverlay<Unit, String>) {
    setOverlay(overlay)
    waitForIdle()
    onNodeWithTag(CONTENT).assertIsDisplayed()
  }

  private fun ComposeUiTest.finishFromContent() {
    onNodeWithTag(CONTENT).performClick()
  }

  /** Finishes without a click, which takes time and can miss a sheet that is moving. */
  private fun finishDirectly(test: ComposeUiTest) {
    test.runOnUiThread { checkNotNull(sheetNavigator).finish(FINISHED) }
  }

  /** Taps the scrim above the sheet. */
  private fun tapOutside(test: ComposeUiTest) {
    test.onNodeWithTag(CONTENT).performTouchInput { click(Offset(centerX, -200f)) }
  }

  private fun swipeSheetDown(test: ComposeUiTest) {
    test.onNodeWithTag(CONTENT).performTouchInput { swipeDown() }
  }

  /** Grabs the sheet, drags it up slowly, and lets go without a fling. */
  private fun dragSheetUp(test: ComposeUiTest) {
    test.onNodeWithTag(CONTENT).performTouchInput {
      down(topCenter + Offset(0f, 5f))
      repeat(20) { moveBy(Offset(0f, -15f)) }
      advanceEventTime(500)
      up()
    }
  }

  private fun pressBack(test: ComposeUiTest) {
    val dispatcher = checkNotNull(backDispatcher) { "The sheet has no back dispatcher" }
    test.runOnUiThread {
      val input = DirectNavigationEventInput()
      dispatcher.addInput(input)
      input.backStarted(NavigationEvent())
      input.backCompleted()
      dispatcher.removeInput(input)
    }
  }

  /** Waits for `show()` to return, then checks that it returned only [expected]. */
  private fun ComposeUiTest.awaitResult(expected: String) {
    waitUntil { results.isNotEmpty() }
    waitForIdle()
    assertEquals(listOf(expected), results)
  }

  private companion object {
    const val CONTENT = "content"
    const val FINISHED = "finished"
    const val DISMISSED = "dismissed"
  }
}
