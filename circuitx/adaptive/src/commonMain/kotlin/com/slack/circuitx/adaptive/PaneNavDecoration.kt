// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.adaptive

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.slack.circuit.foundation.LocalRecordLifecycle
import com.slack.circuit.foundation.NavDecoration
import com.slack.circuit.foundation.ProvideRecordLifecycle
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.navigation.navStackListOf
import com.slack.circuit.runtime.navigation.transform
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.sharedelements.ProvideStaticAnimatedTransitionScope
import com.slack.circuit.sharedelements.SharedElementTransitionScope.AnimatedScope.Navigation
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shows records side by side when [strategy] returns a [PaneScene], and passes the whole stack to
 * [delegate] otherwise.
 *
 * Circuit keeps one back stack in every layout. A fold or unfold only changes how the stack
 * renders, so records never move between stacks and keep their retained and saved state.
 *
 * In a split layout:
 * - The start pane shows the primary record of the scene.
 * - A middle pane shows the secondary record, when the scene has one.
 * - The end pane passes the records above those to [delegate], with a placeholder below them. Back
 *   gestures and their animations act on the end pane only, and going back from the first detail
 *   reveals the placeholder, like the secondary column of an iPad split view.
 *
 * The end pane always renders through the same [delegate] call, so a layout switch never remounts
 * the record that stays there. Circuit wraps each record's content in movable content, so a record
 * keeps its state when it moves between a pane and [delegate]. Each record renders in one place
 * only, because two calls would reuse the same saved state keys.
 *
 * The records of each pane are chosen in composition. The pane widths resolve in measure from the
 * scene. Shared element transitions add a lookahead pass, and both passes resolve the same widths
 * because they measure with the same constraints.
 *
 * @param strategy Decides when to split and which records take the start and middle panes.
 * @param delegate Renders the single layout, and the end pane of a split layout.
 * @param host Receives the layout this decoration chose. Share it with [PaneReplaceInterceptor].
 * @param window Creates the [PaneWindow] for the size of this decoration. Override it to supply
 *   hinges from another source, or to change how many panes fit and how wide they are.
 * @param divider Drawn between panes, at its intrinsic width.
 * @param animationSpec Moves the pane edges when a pane opens, closes, or changes width. The start
 *   and middle panes measure again on each frame of it. Pass `snap()` to resize them in one frame,
 *   which costs less for a heavy start pane.
 * @param paneContainer Wraps each pane, in the bounds of that pane. Use it for app chrome that
 *   belongs to one pane and stays while the records in it change, like a floating toolbar over the
 *   list, a background, or a nested scroll connection. It must call its content one time, from the
 *   same place for every [PanePosition], so a layout switch does not remount the pane. It can read
 *   [LocalPaneState]. It must not fill the width of a start pane that sizes itself.
 * @param dragHandle Draws a handle on the edge between two panes, or null for panes that the user
 *   cannot resize. A horizontal drag on it moves the edge, and the decoration stores the result in
 *   [PaneHost.draggedSplit]. The handle takes its own size and sits in the middle of the edge, over
 *   the panes, so keep it small. It shows for [PaneSplit.Fixed], [PaneSplit.EndFixed], and
 *   [PaneSplit.Fraction] with two panes, in a window with no hinge.
 */
@ExperimentalCircuitAdaptiveApi
@Stable
public class PaneNavDecoration(
  private val strategy: PaneStrategy,
  private val delegate: NavDecoration,
  private val host: PaneHost = PaneHost(),
  private val window: @Composable (DpSize) -> PaneWindow = { rememberPaneWindow(it) },
  private val divider: @Composable () -> Unit = {},
  private val animationSpec: FiniteAnimationSpec<Float> = DefaultPaneAnimationSpec,
  private val paneContainer:
    @Composable
    (position: PanePosition, content: @Composable () -> Unit) -> Unit =
    { _, content ->
      content()
    },
  private val dragHandle: (@Composable () -> Unit)? = null,
) : NavDecoration {

  /** The window insets that the outer panes cover. Tests replace it, as they have no insets. */
  internal var safeDrawingInsets: @Composable () -> WindowInsets = { WindowInsets.safeDrawing }

  /** Shows the records without [PaneHost.navigatingPane], as every record gets [navigator]. */
  @Composable
  override fun <T : NavArgument> DecoratedContent(
    args: NavStackList<T>,
    navigator: Navigator,
    modifier: Modifier,
    content: @Composable (T) -> Unit,
  ) {
    DecoratedContent(args, navigator, modifier) { arg: T, _: Navigator -> content(arg) }
  }

  /** Gives each record a navigator that sets [PaneHost.navigatingPane] while its calls run. */
  @Composable
  override fun <T : NavArgument> DecoratedContent(
    args: NavStackList<T>,
    navigator: Navigator,
    modifier: Modifier,
    content: @Composable (arg: T, navigator: Navigator) -> Unit,
  ) {
    BoxWithConstraints(modifier) {
      // ---- 1. Describe the window ----

      // Hinge bounds arrive in window coordinates. This decoration can start past the edge of
      // the window, like beside a navigation rail, so the strategy and the layout get the
      // hinges in the decoration's own coordinates, measured from its start edge. The position
      // is known after the first placement, so the first frame uses zero.
      var leftInWindow by remember { mutableIntStateOf(0) }
      val windowFromApp = window(DpSize(maxWidth, maxHeight))
      val leftInWindowDp = with(LocalDensity.current) { leftInWindow.toDp() }
      val layoutDirection = LocalLayoutDirection.current
      val paneWindow =
        remember(windowFromApp, leftInWindowDp, layoutDirection) {
          windowFromApp.withHingesInDecoration(leftInWindowDp, layoutDirection)
        }

      // ---- 2. Ask the strategy which records take which pane ----

      // Top first, root last. Forward items stay hidden, as Circuit shows the active record.
      val visible = remember(args) { listOf(args.active) + args.backwardItems }
      // Null means the single layout: the delegate gets the whole stack. The strategy is a key
      // because a new decoration with another strategy composes at this same call site, and
      // would otherwise keep the scene of the old strategy.
      val panes =
        remember(strategy, args, visible, paneWindow) {
          strategy.scene(paneWindow, args)?.let { scene -> resolvePanes(scene, visible) }
        }
      val isSplit = panes != null
      val hostPlaceholder = host.placeholder
      // The placeholder of the scene draws for the screen of the start pane.
      val scenePlaceholder = panes?.scene?.placeholder
      val primaryScreen = panes?.primary?.screen
      val boundScenePlaceholder: (@Composable () -> Unit)? =
        remember(scenePlaceholder, primaryScreen) {
          if (scenePlaceholder != null && primaryScreen != null) {
            { scenePlaceholder(primaryScreen) }
          } else {
            null
          }
        }
      val placeholder =
        when {
          hostPlaceholder == null -> boundScenePlaceholder
          hostPlaceholder === PaneHost.NoPlaceholder -> null
          else -> hostPlaceholder
        }
      // A split scene still shows one pane while nothing is open beside the primary record and
      // nothing reserves that space.
      val showsDetail = panes != null && (panes.abovePrimary.isNotEmpty() || placeholder != null)
      // The user can drag the edge between two panes when no hinge fixes it.
      val canDrag =
        dragHandle != null &&
          showsDetail &&
          panes.secondary == null &&
          paneWindow.separatingHinges.isEmpty() &&
          panes.scene.split.isDraggable
      // The split that the layout uses: the dragged one while it has the type of the scene's
      // split, so the scene still decides which pane has the set width.
      val draggedSplit = host.draggedSplit
      val split =
        if (canDrag && draggedSplit != null && draggedSplit::class == panes.scene.split::class) {
          draggedSplit
        } else {
          panes?.scene?.split
        }
      // Alone in the window, the start pane always gets the full width.
      val primarySizesItself = showsDetail && panes.scene.split is PaneSplit.PrimaryWraps
      val paneCount =
        when {
          !showsDetail -> 1
          panes.secondary != null -> 3
          else -> 2
        }

      // ---- 3. Publish the layout ----

      // Screens read this while they compose, so it carries the layout of this composition.
      val paneState =
        remember(panes, primarySizesItself, paneWindow, paneCount) {
          PaneState(
            scene = panes?.scene,
            detailRoot = panes?.abovePrimary?.lastOrNull()?.screen,
            primarySizesItself = primarySizesItself,
            preferredPaneWidth = paneWindow.preferredPaneWidth,
            paneCount = paneCount,
          )
        }
      // The host serves readers outside composition, like PaneReplaceInterceptor, so it gets the
      // layout once this composition is applied.
      SideEffect {
        host.scene = paneState.scene
        host.detailRoot = paneState.detailRoot
        host.paneCount = paneState.paneCount
        host.strategy = strategy
        host.window = paneWindow
      }

      // ---- 4. Build the stack that the delegate renders ----

      // Split: only the end pane's records, over a placeholder. Single: every record.
      val paneArgs =
        remember(args, panes, placeholder != null) {
          if (panes != null) {
            endPaneStack(args, panes, placeholderShown = placeholder != null)
          } else {
            args.transform<T, PaneArg<T>> { PaneArg.Record(it, PaneRole.Single) }
          }
        }

      // ---- 5. Inputs for the layout below ----

      val safeDrawing = safeDrawingInsets()
      // Insets that a parent already handled, like the start inset under a navigation rail.
      // The measure block reads this, so the first measure already has the value.
      var consumedInsets by remember { mutableStateOf(WindowInsets(0, 0, 0, 0)) }

      // The hinge for PaneSplit.AtHinge. A window without one splits in the middle.
      val hinge = paneWindow.separatingHinges.firstOrNull()
      // The hinge of the last measure. It moves one frame after the first placement, when the
      // decoration learns where it is in the window. That move is a correction, so the edges jump
      // to it.
      val lastHinge = remember { arrayOfNulls<DpRect>(1) }
      // The two edges that move when a pane opens or closes. See the diagram at the measure
      // block below.
      val besideEdge = remember { PaneEdge() }
      val endEdge = remember { PaneEdge() }
      // The edge that the end pane starts at, or null for the single layout.
      var detailEdge by remember { mutableStateOf<PaneEdge?>(null) }
      val animationScope = rememberCoroutineScope()

      // The pane sizes of the last measure, for the drag handle. A drag starts from them and
      // stays inside their limits.
      val dragMetrics = remember { DragMetrics() }
      // The split of the last measure. A change that came from a drag moves the edge with no
      // animation, so the edge stays under the pointer.
      val lastSplit = remember { arrayOfNulls<PaneSplit>(1) }
      val density = LocalDensity.current
      val currentSplit by rememberUpdatedState(split)
      val dragState = rememberDraggableState { delta ->
        // Edges are measured from the start edge, which is on the right in RTL.
        val towardEnd =
          if (layoutDirection == LayoutDirection.Rtl) {
            -delta
          } else {
            delta
          }
        val dragged = dragMetrics.dragBy(towardEnd, currentSplit, density)
        if (dragged != null) {
          host.draggedSplit = dragged
        }
      }

      CompositionLocalProvider(LocalPaneHost provides host, LocalPaneState provides paneState) {
        Layout(
          modifier =
            Modifier.fillMaxSize()
              .onConsumedWindowInsetsChanged { consumedInsets = it }
              .onGloballyPositioned { coordinates ->
                leftInWindow = coordinates.positionInWindow().x.roundToInt()
              },
          content = {
            // Up to five children, each found by its layoutId in the measure block:
            // the start pane, a divider, the middle pane, a second divider, and the delegate.

            // Start pane and its divider. Beside another pane, it does not reach the end edge of
            // the window, so it takes no end inset. Alone, it has the full width and keeps the
            // inset.
            if (panes != null) {
              val primaryInsets =
                if (showsDetail) {
                  Modifier.consumeWindowInsets(safeDrawing.only(WindowInsetsSides.End))
                } else {
                  Modifier
                }
              Box(Modifier.layoutId(PrimaryPaneId).then(primaryInsets)) {
                paneContainer(PanePosition.Start) {
                  // A pane that sizes itself keeps the width of its content, so nothing here may
                  // fill it.
                  StaticPane(PaneRole.Primary, fillWidth = !primarySizesItself) {
                    content(panes.primary, PaneRecordNavigator(navigator, panes.primary.key, host))
                  }
                }
              }
              Box(Modifier.layoutId(DividerId)) { divider() }
            }
            // Middle pane and its divider, for three panes. It touches neither window edge.
            if (panes?.secondary != null) {
              Box(
                Modifier.layoutId(SecondaryPaneId)
                  .consumeWindowInsets(safeDrawing.only(WindowInsetsSides.Horizontal))
              ) {
                paneContainer(PanePosition.Middle) {
                  StaticPane(panes.roleOf(panes.secondary), fillWidth = true) {
                    content(
                      panes.secondary,
                      PaneRecordNavigator(navigator, panes.secondary.key, host),
                    )
                  }
                }
              }
              Box(Modifier.layoutId(SecondDividerId)) { divider() }
            }
            // The delegate. It is the whole layout when single, and the end pane when split.
            // It is always this one call, so a layout switch never remounts what it shows.
            val detailInsets =
              if (isSplit) {
                Modifier.consumeWindowInsets(safeDrawing.only(WindowInsetsSides.Start))
              } else {
                Modifier
              }
            Box(
              Modifier.layoutId(DetailPaneId)
                // The end pane stays at its final layout position and slides with a draw
                // offset. Shared elements inside it then see one stable position, where a
                // moving layout position makes them lose their place.
                .graphicsLayer {
                  val offset = detailEdge?.offsetFromTarget ?: 0f
                  // Edges are measured from the start edge, which is on the right in RTL.
                  translationX =
                    if (layoutDirection == LayoutDirection.Rtl) {
                      -offset
                    } else {
                      offset
                    }
                }
                .then(detailInsets)
            ) {
              // The container is this one call in both layouts, for the same reason.
              val position =
                if (isSplit) {
                  PanePosition.End
                } else {
                  PanePosition.Single
                }
              paneContainer(position) {
                delegate.DecoratedContent(paneArgs, navigator, Modifier.fillMaxSize()) {
                  arg,
                  recordNavigator ->
                  when (arg) {
                    is PaneArg.Record -> {
                      // The start and middle panes show their records. The delegate can still ask
                      // for one of them while it animates out after a layout switch.
                      if (panes == null || !panes.isStatic(arg.record)) {
                        // Each entry keeps the role it had in its own stack, so a detail animating
                        // out keeps its chrome while a replacement animates in.
                        CompositionLocalProvider(LocalPaneRole provides arg.role) {
                          content(
                            arg.record,
                            PaneRecordNavigator(recordNavigator, arg.record.key, host),
                          )
                        }
                      }
                    }
                    is PaneArg.Placeholder -> placeholder?.invoke()
                  }
                }
              }
            }
            // The drag handle. It is the last child, so it draws over the panes and gets the
            // pointer first. It stays composed while the layout is split and moves off screen
            // when the edge cannot move.
            if (dragHandle != null && panes != null) {
              Box(
                Modifier.layoutId(DragHandleId)
                  .draggable(
                    state = dragState,
                    orientation = Orientation.Horizontal,
                    enabled = canDrag,
                    onDragStarted = { dragMetrics.startDrag() },
                  )
              ) {
                dragHandle()
              }
            }
          },
        ) { measurables, constraints ->
          // The names used below, for two panes and for three:
          //
          //   0        primaryWidth  besideStart                      width
          //   |  start pane  | divider |          end pane             |
          //
          //   0        primaryWidth  besideStart            endStart  width
          //   |  start pane  | divider | middle pane | divider | end pane |
          //
          // A "target" value is where an edge ends up. The value without that prefix is where
          // the edge is in this frame, while it animates to the target.
          val width = constraints.maxWidth
          val height = constraints.maxHeight
          val detail = measurables.first { it.layoutId == DetailPaneId }
          val primary = measurables.firstOrNull { it.layoutId == PrimaryPaneId }
          val dividerMeasurable = measurables.firstOrNull { it.layoutId == DividerId }

          // ---- Single layout: the delegate fills the decoration ----
          if (panes == null || primary == null || dividerMeasurable == null) {
            // The top record has the full width. If the next layout splits at this width, the
            // start pane resizes from here and the end pane slides in. A third pane starts at its
            // final width.
            besideEdge.snapTo(width, width)
            endEdge.reset()
            detailEdge = null
            lastHinge[0] = hinge
            val only = detail.measure(Constraints.fixed(width, height))
            return@Layout layout(width, height) { only.placeRelative(0, 0) }
          }
          val handle = measurables.firstOrNull { it.layoutId == DragHandleId }
          // The handle takes the size it asks for, and it is measured in every branch.
          val handlePlaceable = handle?.measure(Constraints(maxWidth = width, maxHeight = height))
          val secondary = measurables.firstOrNull { it.layoutId == SecondaryPaneId }
          val secondDividerMeasurable = measurables.firstOrNull { it.layoutId == SecondDividerId }
          // Every child is measured and placed in every branch, off screen when hidden. Shared
          // element transitions run a lookahead pass, and a child placed without a lookahead
          // measurement throws.
          val dividerWidth =
            if (showsDetail) {
              dividerMeasurable.maxIntrinsicWidth(height).coerceIn(0, width)
            } else {
              0
            }

          // The insets that the outer panes cover. A pane adds only what no parent consumed,
          // so a rail that pads itself for a cutout does not widen the list beside it.
          val openInsets = safeDrawing.exclude(consumedInsets)
          val insetLeft = openInsets.getLeft(this, layoutDirection)
          val insetRight = openInsets.getRight(this, layoutDirection)
          val startInset: Int
          val endInset: Int
          if (layoutDirection == LayoutDirection.Rtl) {
            startInset = insetRight
            endInset = insetLeft
          } else {
            startInset = insetLeft
            endInset = insetRight
          }

          val hingeMoved = lastHinge[0] != hinge
          lastHinge[0] = hinge

          // ---- Where the start pane ends, from the split in use ----
          val scenePaneSplit = split ?: panes.scene.split
          val splitDragged = canDrag && lastSplit[0] != null && lastSplit[0] != scenePaneSplit
          lastSplit[0] = scenePaneSplit
          // The start pane when it picks its own width. It is measured once, at its final size.
          var wrappedPrimary: Placeable? = null
          // The final width of the start pane, and where the area beside it starts, before the
          // limits of a drag apply.
          val splitPrimaryWidth: Int
          val splitBesideStart: Int
          when {
            // Nothing beside the start pane, so it takes the full width.
            !showsDetail -> {
              splitPrimaryWidth = width
              splitBesideStart = width
            }
            // A width from the strategy, plus the start inset that the start pane covers.
            scenePaneSplit is PaneSplit.Fixed -> {
              splitPrimaryWidth =
                (startInset + scenePaneSplit.primaryWidth.roundToPx()).coerceIn(0, width)
              splitBesideStart = splitPrimaryWidth + dividerWidth
            }
            // A width for the end pane, plus the end inset that it covers. The divider takes
            // its width from the start pane.
            scenePaneSplit is PaneSplit.EndFixed -> {
              val endWidth = (endInset + scenePaneSplit.endWidth.roundToPx()).coerceIn(0, width)
              splitBesideStart = width - endWidth
              splitPrimaryWidth = (splitBesideStart - dividerWidth).coerceAtLeast(0)
            }
            scenePaneSplit is PaneSplit.Fraction -> {
              splitPrimaryWidth =
                ((width - dividerWidth) * scenePaneSplit.primaryFraction).roundToInt()
              splitBesideStart = splitPrimaryWidth + dividerWidth
            }
            scenePaneSplit is PaneSplit.PrimaryWraps -> {
              // The start pane picks its width here. The same constraints go in on the lookahead
              // pass and on the main pass, so both get the same split.
              val room = (width - dividerWidth).coerceAtLeast(0)
              val maxWidth =
                if (scenePaneSplit.maxWidth.isSpecified) {
                  scenePaneSplit.maxWidth.roundToPx().coerceIn(0, room)
                } else {
                  room
                }
              val placeable =
                primary.measure(
                  Constraints(
                    minWidth = 0,
                    maxWidth = maxWidth,
                    minHeight = height,
                    maxHeight = height,
                  )
                )
              wrappedPrimary = placeable
              splitPrimaryWidth = placeable.width
              splitBesideStart = splitPrimaryWidth + dividerWidth
            }
            // PaneSplit.AtHinge with a hinge: the start pane ends where the hinge starts, and the
            // next pane starts where the hinge ends.
            hinge != null -> {
              splitPrimaryWidth = hinge.left.roundToPx().coerceIn(0, width)
              splitBesideStart = maxOf(hinge.right.roundToPx(), splitPrimaryWidth + dividerWidth)
            }
            // PaneSplit.AtHinge with no hinge: two equal panes.
            else -> {
              splitPrimaryWidth = (width - dividerWidth) / 2
              splitBesideStart = splitPrimaryWidth + dividerWidth
            }
          }

          // ---- Limits of a drag ----
          // A dragged edge leaves each pane a minimum width, also after the window shrinks.
          val minPaneWidth = MinDraggedPaneWidth.roundToPx()
          val maxPrimaryWidth = width - dividerWidth - minPaneWidth
          val limitDrag =
            canDrag && scenePaneSplit === draggedSplit && maxPrimaryWidth >= minPaneWidth
          val targetPrimaryWidth =
            if (limitDrag) {
              splitPrimaryWidth.coerceIn(minPaneWidth, maxPrimaryWidth)
            } else {
              splitPrimaryWidth
            }
          val targetBesideStart = targetPrimaryWidth + (splitBesideStart - splitPrimaryWidth)
          dragMetrics.update(
            primaryWidth = targetPrimaryWidth,
            minPrimaryWidth = minPaneWidth,
            maxPrimaryWidth = maxPrimaryWidth,
            width = width,
            dividerWidth = dividerWidth,
            startInset = startInset,
            endInset = endInset,
          )

          // ---- Animate that edge and measure the start pane ----
          // The edge moves to its target over a few frames, so the start pane resizes while the
          // end pane slides. The lookahead pass gets the same position as the main pass.
          val besideStart =
            besideEdge.animateTo(
              newTarget = targetBesideStart,
              width = width,
              coroutineScope = animationScope,
              animationSpec = animationSpec,
              snap = hingeMoved || splitDragged,
            )
          // The gap between the start pane and the next one (a divider or a hinge) keeps its
          // size while the edge moves.
          val gapWidth = targetBesideStart - targetPrimaryWidth
          val primaryWidth = (besideStart - gapWidth).coerceAtLeast(0)
          val primaryPlaceable =
            wrappedPrimary ?: primary.measure(Constraints.fixed(primaryWidth, height))
          val dividerPlaceable = dividerMeasurable.measure(Constraints.fixed(dividerWidth, height))
          val targetBesideWidth = (width - targetBesideStart).coerceAtLeast(0)

          // ---- Two panes: the delegate takes everything beside the start pane ----
          if (secondary == null || secondDividerMeasurable == null) {
            // The end pane keeps its full width while it slides, so its content does not reflow
            // on the way. After it closes, it keeps the last width it had, off screen.
            if (targetBesideWidth > 0) {
              besideEdge.lastPaneWidth = targetBesideWidth
            }
            val detailPlaceable =
              detail.measure(Constraints.fixed(besideEdge.lastPaneWidth, height))
            // A third pane opens from where the end pane is now.
            endEdge.snapTo(besideStart, width)
            detailEdge = besideEdge
            return@Layout layout(width, height) {
              primaryPlaceable.placeRelative(0, 0)
              dividerPlaceable.placeRelative(primaryWidth, 0)
              // At its target. The draw offset from detailEdge makes it slide.
              detailPlaceable.placeRelative(targetBesideStart, 0)
              if (handlePlaceable != null) {
                if (canDrag) {
                  // Centered on the gap between the panes, and in the height.
                  val gapCenter = primaryWidth + gapWidth / 2
                  handlePlaceable.placeRelative(
                    x = gapCenter - handlePlaceable.width / 2,
                    y = (height - handlePlaceable.height) / 2,
                  )
                } else {
                  handlePlaceable.placeRelative(width, 0)
                }
              }
            }
          }

          // ---- Three panes: the delegate has a set width, the middle pane takes the rest ----
          val secondDividerWidth =
            secondDividerMeasurable.maxIntrinsicWidth(height).coerceIn(0, targetBesideWidth)
          val endRoom = targetBesideWidth - secondDividerWidth
          val endWidth =
            if (panes.scene.endPaneWidth.isSpecified) {
              panes.scene.endPaneWidth.roundToPx().coerceIn(0, endRoom)
            } else {
              endRoom / 2
            }
          val targetEndStart = width - endWidth
          val endStart =
            endEdge.animateTo(
              newTarget = targetEndStart,
              width = width,
              coroutineScope = animationScope,
              animationSpec = animationSpec,
              snap = hingeMoved,
            )
          detailEdge = endEdge
          // The middle pane sits between the two moving edges, so it resizes as either one moves.
          val secondaryWidth = (endStart - secondDividerWidth - besideStart).coerceAtLeast(0)
          val secondaryPlaceable = secondary.measure(Constraints.fixed(secondaryWidth, height))
          val secondDividerPlaceable =
            secondDividerMeasurable.measure(Constraints.fixed(secondDividerWidth, height))
          val detailPlaceable = detail.measure(Constraints.fixed(endWidth, height))
          besideEdge.lastPaneWidth = endWidth
          layout(width, height) {
            primaryPlaceable.placeRelative(0, 0)
            dividerPlaceable.placeRelative(primaryWidth, 0)
            secondaryPlaceable.placeRelative(besideStart, 0)
            secondDividerPlaceable.placeRelative(besideStart + secondaryWidth, 0)
            detailPlaceable.placeRelative(targetEndStart, 0)
            // Three panes have no drag handle. It stays placed, off screen.
            handlePlaceable?.placeRelative(width, 0)
          }
        }
      }
    }
  }
}

/**
 * The position of a pane edge, in pixels from the start of the decoration. It moves to each new
 * target with an animation, and jumps when the decoration first lays out or changes width, like on
 * a rotation.
 */
@Stable
private class PaneEdge {
  private var position by mutableFloatStateOf(0f)
  private var animation: Job? = null
  private var initialized = false
  private var target = 0
  private var layoutWidth = -1

  /** The last width of the pane that starts at this edge, kept for after the pane closes. */
  var lastPaneWidth = 0

  /**
   * How far the edge is from its target, in pixels. The end pane draws with this offset, so it
   * slides while its layout position stays at the target.
   */
  val offsetFromTarget: Float
    get() = position - target

  /** Moves the edge to [newPosition] with no animation. */
  fun snapTo(newPosition: Int, width: Int) {
    if (!initialized || target != newPosition || layoutWidth != width) {
      animation?.cancel()
      position = newPosition.toFloat()
      target = newPosition
      layoutWidth = width
      initialized = true
    }
  }

  /**
   * Returns where the edge is in this frame on its way to [newTarget]. The read of the position
   * makes the layout measure again on each frame of the animation.
   *
   * @param snap Jumps to [newTarget], for a move that corrects the layout.
   */
  fun animateTo(
    newTarget: Int,
    width: Int,
    coroutineScope: CoroutineScope,
    animationSpec: FiniteAnimationSpec<Float>,
    snap: Boolean,
  ): Int {
    // First layout, or the decoration changed width: nothing sensible to animate from.
    if (!initialized || layoutWidth != width || snap || animationSpec is SnapSpec) {
      snapTo(newTarget, width)
      return newTarget
    }
    // A new target at the same width, like a pane that opened: start from where the edge is
    // now, which also covers a target that changes mid-animation.
    if (target != newTarget) {
      val from = position
      target = newTarget
      animation?.cancel()
      animation = coroutineScope.launch {
        animate(from, newTarget.toFloat(), animationSpec = animationSpec) { value, _ ->
          position = value
        }
      }
    }
    return position.roundToInt()
  }

  /** Forgets the position, so the next layout jumps to its target. */
  fun reset() {
    animation?.cancel()
    initialized = false
    layoutWidth = -1
  }
}

/** The narrowest pane that a drag leaves on either side of the edge. */
private val MinDraggedPaneWidth = 200.dp

/** Whether the user can move the edge of this split. A hinge or the content fixes the others. */
private val PaneSplit.isDraggable: Boolean
  get() = this is PaneSplit.Fixed || this is PaneSplit.EndFixed || this is PaneSplit.Fraction

/**
 * The pane sizes of the last measure, in pixels, and the position of the drag in progress. The
 * measure block writes the sizes and the drag callbacks read them, so they are plain fields.
 */
private class DragMetrics {
  private var primaryWidth = 0
  private var minPrimaryWidth = 0
  private var maxPrimaryWidth = 0
  private var width = 0
  private var dividerWidth = 0
  private var startInset = 0
  private var endInset = 0

  /** Where the pointer has moved the end of the start pane to, before the limits apply. */
  private var dragPosition = 0f

  fun update(
    primaryWidth: Int,
    minPrimaryWidth: Int,
    maxPrimaryWidth: Int,
    width: Int,
    dividerWidth: Int,
    startInset: Int,
    endInset: Int,
  ) {
    this.primaryWidth = primaryWidth
    this.minPrimaryWidth = minPrimaryWidth
    this.maxPrimaryWidth = maxPrimaryWidth
    this.width = width
    this.dividerWidth = dividerWidth
    this.startInset = startInset
    this.endInset = endInset
  }

  /** Starts a drag from where the start pane ends now. */
  fun startDrag() {
    dragPosition = primaryWidth.toFloat()
  }

  /**
   * Moves the drag by [delta] pixels toward the end edge. Returns a split of the type of [current]
   * that puts the edge there, inside the limits, or null when the edge cannot move.
   */
  fun dragBy(delta: Float, current: PaneSplit?, density: Density): PaneSplit? {
    if (maxPrimaryWidth < minPrimaryWidth) {
      return null
    }
    dragPosition += delta
    val primary = dragPosition.coerceIn(minPrimaryWidth.toFloat(), maxPrimaryWidth.toFloat())
    return with(density) {
      when (current) {
        is PaneSplit.Fixed -> PaneSplit.Fixed((primary - startInset).toDp())
        is PaneSplit.EndFixed -> {
          PaneSplit.EndFixed((width - dividerWidth - primary - endInset).toDp())
        }
        is PaneSplit.Fraction -> {
          PaneSplit.Fraction((primary / (width - dividerWidth)).coerceIn(0f, 1f))
        }
        else -> null
      }
    }
  }
}

/** The default pane edge animation. Its threshold is one pixel, the unit of an edge position. */
internal val DefaultPaneAnimationSpec: FiniteAnimationSpec<Float> =
  spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 1f)

/**
 * Renders a record that stays in a pane outside the delegate, so it has no transitions of its own.
 *
 * @param fillWidth False for a pane that sizes itself, which must keep the width of its content.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun StaticPane(role: PaneRole, fillWidth: Boolean, content: @Composable () -> Unit) {
  val fill =
    if (fillWidth) {
      Modifier.fillMaxSize()
    } else {
      Modifier.fillMaxHeight()
    }
  // Circuit marks only the top record active and pauses the rest. This record stays visible, so
  // it follows the lifecycle of the decoration.
  ProvideRecordLifecycle(isActive = LocalRecordLifecycle.current.isActive) {
    // Shared elements in the record need a Navigation scope while it sits outside the delegate's
    // transitions.
    ProvideStaticAnimatedTransitionScope(Navigation, fill) {
      CompositionLocalProvider(LocalPaneRole provides role, content = content)
    }
  }
}

/**
 * Returns this window with its hinges moved from window coordinates to the coordinates of a
 * decoration whose left edge is [left] from the left edge of the window. Hinges outside the
 * decoration are dropped.
 *
 * The result measures each hinge from the start edge of the decoration, which is its right edge in
 * a right-to-left layout. The layout places panes from the start edge, so a pane that ends at
 * `hinge.left` ends at the hinge in both directions.
 */
private fun PaneWindow.withHingesInDecoration(
  left: Dp,
  layoutDirection: LayoutDirection,
): PaneWindow {
  if (separatingHinges.isEmpty()) {
    return this
  }
  val shifted =
    separatingHinges
      .map { hinge ->
        val hingeLeft = hinge.left - left
        val hingeRight = hinge.right - left
        if (layoutDirection == LayoutDirection.Rtl) {
          DpRect(size.width - hingeRight, hinge.top, size.width - hingeLeft, hinge.bottom)
        } else {
          DpRect(hingeLeft, hinge.top, hingeRight, hinge.bottom)
        }
      }
      .filter { it.left > 0.dp && it.right < size.width }
  if (shifted == separatingHinges) {
    return this
  }
  return PaneWindow(
    size = size,
    sizeClass = sizeClass,
    separatingHinges = shifted,
    maxPanes = maxPanes,
    preferredPaneWidth = preferredPaneWidth,
  )
}

private const val PrimaryPaneId = "primary"
private const val DividerId = "divider"
private const val SecondaryPaneId = "secondary"
private const val SecondDividerId = "second-divider"
private const val DetailPaneId = "detail"
private const val DragHandleId = "drag-handle"

/**
 * A resolved [scene].
 *
 * @property primary The record for the start pane.
 * @property abovePrimary Every record above [primary], top first.
 * @property secondary The record for the middle pane, or null for two panes.
 * @property endPane The records for the end pane, top first: those above [secondary], or
 *   [abovePrimary] for two panes.
 */
private data class Panes<T : NavArgument>(
  val scene: PaneScene,
  val primary: T,
  val abovePrimary: List<T>,
  val secondary: T?,
  val endPane: List<T>,
) {
  /** Whether [record] renders in a pane outside the delegate. */
  fun isStatic(record: T): Boolean {
    return record.key == primary.key || record.key == secondary?.key
  }

  /**
   * The role of a record above [primary]. A record keeps its detail role when it moves to the
   * middle pane, so its chrome stays the same.
   *
   * For the stack `Profile, Thread, Conversation, Inbox` (top first) with `Inbox` as [primary]:
   * - Two panes: `Conversation` is `DetailRoot`, the two above it are `DetailStacked`.
   * - Three panes with `Thread` as [secondary]: `Profile` is `ExtraRoot`, `Thread` is
   *   `DetailStacked`, and the hidden `Conversation` is still `DetailRoot`.
   */
  fun roleOf(record: T): PaneRole {
    // The end pane holds extra screens only while a middle pane exists.
    val inExtraPane = secondary != null && endPane.any { it.key == record.key }
    return when {
      // Lists are top first, so the last entry is the bottom of its pane.
      inExtraPane && record.key == endPane.last().key -> PaneRole.ExtraRoot
      inExtraPane -> PaneRole.ExtraStacked
      record.key == abovePrimary.lastOrNull()?.key -> PaneRole.DetailRoot
      else -> PaneRole.DetailStacked
    }
  }
}

/**
 * Finds the records that [scene] names in [visible] (top first), or null when it names none.
 *
 * For `visible = [Profile, Conversation, Inbox, Home]` and a scene with `Inbox` as primary:
 * - `abovePrimary` is `[Profile, Conversation]`, and `Home` stays hidden.
 * - With no secondary key, `endPane` is `[Profile, Conversation]`.
 * - With `Conversation` as secondary, `endPane` is `[Profile]`.
 */
private fun <T : NavArgument> resolvePanes(scene: PaneScene, visible: List<T>): Panes<T>? {
  val primaryIndex = visible.indexOfFirst { it.key == scene.primaryKey }
  if (primaryIndex < 0) {
    return null
  }
  // Lower indexes are higher on the stack, so everything before the primary is above it.
  val abovePrimary = visible.subList(0, primaryIndex)
  // A middle pane needs a record of its own and at least one record above it for the end pane.
  // These two splits describe two panes only.
  val splitFitsThreePanes = scene.split !is PaneSplit.AtHinge && scene.split !is PaneSplit.EndFixed
  val secondaryIndex =
    scene.secondaryKey
      ?.takeIf { splitFitsThreePanes }
      ?.let { key -> abovePrimary.indexOfFirst { it.key == key } }
      ?.takeIf { it > 0 }
  return Panes(
    scene = scene,
    primary = visible[primaryIndex],
    abovePrimary = abovePrimary,
    secondary = secondaryIndex?.let { abovePrimary[it] },
    endPane = secondaryIndex?.let { abovePrimary.subList(0, it) } ?: abovePrimary,
  )
}

/** An entry in the delegate's stack: a back stack record, or the placeholder below the details. */
internal sealed interface PaneArg<out T : NavArgument> : NavArgument {
  /** A back stack [record], with the [role] it has in the stack it belongs to. */
  data class Record<T : NavArgument>(val record: T, val role: PaneRole) : PaneArg<T> {
    override val key: String
      get() = record.key

    override val screen: Screen
      get() = record.screen
  }

  /**
   * The entry below the records of the end pane.
   *
   * @param shown The app draws a placeholder, so the end pane is visible while this entry is on
   *   top. Without one, the pane opens and closes with the first record.
   */
  data class Placeholder(val shown: Boolean) : PaneArg<Nothing> {
    override val key: String
      get() = "circuitx-adaptive-pane-placeholder"

    override val screen: Screen
      get() = PanePlaceholderScreen
  }
}

/** The placeholder's screen. It never enters the back stack. */
internal data object PanePlaceholderScreen : Screen

/**
 * The records of the end pane of [panes] (top first), over a placeholder.
 *
 * The placeholder is the root of this stack. The delegate then treats the first record in the end
 * pane as a push over it, so that record gets an enter transition, and a pop back to the start
 * pane's record alone plays as a pop to the placeholder.
 *
 * For an end pane of `[Profile, Conversation]`, the delegate gets `Profile` as active, with
 * `Conversation` and then the placeholder behind it. For an empty end pane, the placeholder is the
 * only entry.
 */
private fun <T : NavArgument> endPaneStack(
  args: NavStackList<T>,
  panes: Panes<T>,
  placeholderShown: Boolean,
): NavStackList<PaneArg<T>> {
  val endPane = panes.endPane
  val placeholder: PaneArg<T> = PaneArg.Placeholder(placeholderShown)
  val toArg: (T) -> PaneArg<T> = { record -> PaneArg.Record(record, panes.roleOf(record)) }
  // Forward records are above the top of the stack, so they stack over the end pane's records.
  val forwardRole =
    if (panes.secondary != null) {
      PaneRole.ExtraStacked
    } else {
      PaneRole.DetailStacked
    }
  val forward = args.forwardItems.map { record -> PaneArg.Record(record, forwardRole) }
  if (endPane.isEmpty()) {
    return navStackListOf(forwardItems = forward, activeItem = placeholder)
  }
  return navStackListOf(
    forwardItems = forward,
    activeItem = toArg(endPane.first()),
    backwardItems = endPane.drop(1).map(toArg) + placeholder,
  )
}
