// Copyright (C) 2022 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.overlays

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetDefaults
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.slack.circuit.foundation.internal.shouldEnableNavEventHandler
import com.slack.circuit.overlay.Overlay
import com.slack.circuit.overlay.OverlayNavigator
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.internal.rememberStableCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * An [Overlay] that shows a [ModalBottomSheet] with the given [model] and [content]. When the sheet
 * is dismissed, it emits a [Result] type to the [OverlayNavigator]. This is useful for showing
 * temporary content in a sheet that you want to return back to the calling UI, such as a picker UI
 * or user input prompt.
 *
 * @property model The model to pass to the [content] composable. This should be thought of like a
 *   state model.
 * @property dismissOnTapOutside Controls whether the sheet can be dismissed by tapping outside of
 *   it.
 * @property onDismiss A callback that is invoked when the sheet is dismissed with a result. This is
 *   required if [dismissOnTapOutside] is true.
 * @property content The Composable content to show in the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
public class BottomSheetOverlay<Model : Any, Result : Any>
private constructor(
  private val model: Model,
  private val dismissOnTapOutside: Boolean,
  private val onDismiss: (() -> Result)?,
  private val sheetShape: Shape?,
  private val sheetContainerColor: Color?,
  private val tonalElevation: Dp?,
  private val dragHandle: (@Composable () -> Unit)?,
  private val skipPartiallyExpandedState: Boolean,
  private val properties: ModalBottomSheetProperties,
  private val contentWindowInsets: @Composable () -> WindowInsets,
  private val content: @Composable (Model, OverlayNavigator<Result>) -> Unit,
) : Overlay<Result> {

  /**
   * Constructs a new [BottomSheetOverlay] that will not dismiss when tapped outside of the sheet.
   * This means that only the [content] can finish the overlay. Additionally the appearance of the
   * sheet can be customized.
   *
   * @param sheetContainerColor set the container color of the ModalBottomSheet
   * @param dragHandle customize the drag handle of the sheet
   * @param skipPartiallyExpandedState indicates if the Sheet should be expanded per default (if
   *   it's height exceed the partial height threshold)
   * @param isFocusable corresponds to [ModalBottomSheetProperties.isFocusable] and will be passed
   *   on to the final sheet as such.
   * @param contentWindowInsets the window insets for the sheet content. Defaults to
   *   [BottomSheetDefaults.windowInsets].
   */
  public constructor(
    model: Model,
    sheetContainerColor: Color? = null,
    tonalElevation: Dp? = null,
    sheetShape: Shape? = null,
    dragHandle: @Composable (() -> Unit)? = null,
    skipPartiallyExpandedState: Boolean = false,
    isFocusable: Boolean = true,
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    content: @Composable (Model, OverlayNavigator<Result>) -> Unit,
  ) : this(
    model = model,
    dismissOnTapOutside = false,
    onDismiss = null,
    dragHandle = dragHandle,
    sheetShape = sheetShape,
    sheetContainerColor = sheetContainerColor,
    tonalElevation = tonalElevation,
    skipPartiallyExpandedState = skipPartiallyExpandedState,
    properties = createBottomSheetProperties(shouldDismissOnBackPress = false),
    contentWindowInsets = contentWindowInsets,
    content = content,
  )

  /**
   * Constructs a new [BottomSheetOverlay] that will dismiss when tapped outside of the sheet.
   * [onDismiss] is required in this case to offer a default value in this event. Additionally the
   * appearance of the sheet can be customized.
   *
   * @param sheetContainerColor set the container color of the ModalBottomSheet
   * @param dragHandle customize the drag handle of the sheet
   * @param skipPartiallyExpandedState indicates if the Sheet should be expanded per default (if
   *   it's height exceed the partial height threshold)
   * @param properties any [ModalBottomSheetProperties]. Defaults to
   *   [ModalBottomSheetDefaults.properties].
   * @param contentWindowInsets the window insets for the sheet content. Defaults to
   *   [BottomSheetDefaults.windowInsets].
   */
  public constructor(
    model: Model,
    onDismiss: (() -> Result),
    sheetContainerColor: Color? = null,
    tonalElevation: Dp? = null,
    sheetShape: Shape? = null,
    dragHandle: @Composable (() -> Unit)? = null,
    skipPartiallyExpandedState: Boolean = false,
    properties: ModalBottomSheetProperties = DEFAULT_PROPERTIES,
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    content: @Composable (Model, OverlayNavigator<Result>) -> Unit,
  ) : this(
    model = model,
    dismissOnTapOutside = true,
    onDismiss = onDismiss,
    dragHandle = dragHandle,
    sheetShape = sheetShape,
    sheetContainerColor = sheetContainerColor,
    tonalElevation = tonalElevation,
    skipPartiallyExpandedState = skipPartiallyExpandedState,
    properties = properties,
    contentWindowInsets = contentWindowInsets,
    content = content,
  )

  @OptIn(ExperimentalComposeUiApi::class, InternalCircuitApi::class)
  @Composable
  override fun Content(navigator: OverlayNavigator<Result>) {
    var hasShown by remember { mutableStateOf(false) }
    // Set once the content finishes the overlay, while the sheet is still closing
    var pendingResult by remember { mutableStateOf<Result?>(null) }
    val sheetState =
      rememberModalBottomSheetState(
        skipPartiallyExpanded = skipPartiallyExpandedState,
        confirmValueChange = { newValue ->
          // This also gates sheetState.hide() and sheetState.show()
          if (pendingResult != null) {
            // The content has finished, so the sheet can only close. A show() that runs after an
            // early finish must not open it again.
            newValue == SheetValue.Hidden
          } else if (hasShown && newValue == SheetValue.Hidden) {
            dismissOnTapOutside
          } else {
            true
          }
        },
      )

    ModalBottomSheet(
      content = {
        val coroutineScope = rememberStableCoroutineScope()
        val isBackEnabled = sheetState.isVisible && shouldEnableNavEventHandler()
        if (isBackEnabled) {
          NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
          ) {
            coroutineScope
              .launch { sheetState.hide() }
              .invokeOnCompletion {
                if (!sheetState.isVisible) {
                  navigator.finish(hiddenResult(pendingResult))
                }
              }
          }
        }
        // Delay setting the result until we've finished dismissing
        content(model) { result ->
          // This is the OverlayNavigator.finish() callback
          coroutineScope.launch {
            // Only the first finish hides the sheet. Later ones just replace the result.
            val isClosing = pendingResult != null
            pendingResult = result
            if (!isClosing) {
              sheetState.hideUntilHidden()
              // The sheet stays Hidden until it has fully opened. If the content finishes before
              // that, currentValue never changes and the collector below doesn't run.
              navigator.finish(hiddenResult(pendingResult))
            }
          }
        }
      },
      sheetState = sheetState,
      // Once the content has finished, a drag must not open the sheet again
      sheetGesturesEnabled = pendingResult == null,
      shape = sheetShape ?: RoundedCornerShape(32.dp),
      containerColor = sheetContainerColor ?: BottomSheetDefaults.ContainerColor,
      tonalElevation = tonalElevation ?: 0.dp,
      dragHandle = dragHandle ?: { BottomSheetDefaults.DragHandle() },
      contentWindowInsets = contentWindowInsets,
      onDismissRequest = {
        // Only possible if dismissOnTapOutside is true or the content has already finished
        navigator.finish(hiddenResult(pendingResult))
      },
      properties = properties,
    )

    LaunchedEffect(model, onDismiss) {
      snapshotFlow { sheetState.currentValue }
        .collect { newValue ->
          if (hasShown && newValue == SheetValue.Hidden) {
            // This is apparently as close as we can get to an "onDismiss" callback, which
            // unfortunately has no animation
            navigator.finish(hiddenResult(pendingResult))
          }
        }
    }
    LaunchedEffect(model, onDismiss) {
      hasShown = true
      sheetState.show()
    }
  }

  /**
   * Hides the sheet and returns once it is hidden. A drag that is in progress, or the settle
   * animation after it, cancels [SheetState.hide], so this tries again on the next frame. Turn off
   * the sheet's gestures first, or the user can hold it open.
   */
  private suspend fun SheetState.hideUntilHidden() {
    while (true) {
      try {
        hide()
        return
      } catch (_: CancellationException) {
        // Stop if this coroutine was cancelled, and not only the animation
        currentCoroutineContext().ensureActive()
        withFrameNanos {}
      }
    }
  }

  /**
   * Returns the result to finish with once the sheet is hidden. A [pendingResult] from the content
   * wins over [onDismiss], because the user can still tap outside, swipe, or go back while the
   * sheet closes.
   */
  private fun hiddenResult(pendingResult: Result?): Result =
    pendingResult ?: onDismiss?.invoke() ?: error("no result!")
}

@OptIn(ExperimentalMaterial3Api::class)
internal val DEFAULT_PROPERTIES: ModalBottomSheetProperties = ModalBottomSheetDefaults.properties

@OptIn(ExperimentalMaterial3Api::class)
internal expect fun createBottomSheetProperties(
  shouldDismissOnBackPress: Boolean = DEFAULT_PROPERTIES.shouldDismissOnBackPress
): ModalBottomSheetProperties
