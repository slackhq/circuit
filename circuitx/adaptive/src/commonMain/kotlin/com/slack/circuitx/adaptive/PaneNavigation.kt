// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuitx.adaptive

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import com.slack.circuit.foundation.LocalCircuit
import com.slack.circuit.foundation.NavDecoration
import com.slack.circuit.foundation.animation.AnimatedNavDecoration
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuitx.navigation.intercepting.NavigationInterceptor
import com.slack.circuitx.navigation.intercepting.rememberInterceptingNavigator

/**
 * The parts of pane navigation that share one [PaneHost]. Pass [navigator] and [decoration] to
 * `NavigableCircuitContent`.
 *
 * Create one with [rememberPaneNavigation]. It destructures in the order [navigator], [decoration],
 * [host]:
 * ```kotlin
 * val (paneNavigator, decoration) = rememberPaneNavigation(navigator)
 * ```
 */
@ExperimentalCircuitAdaptiveApi
@Stable
public class PaneNavigation
internal constructor(
  /** The state that [decoration] writes. Set [PaneHost.placeholder] here. */
  public val host: PaneHost,
  /** The navigator for `NavigableCircuitContent`. It runs the pane interceptors. */
  public val navigator: Navigator,
  /** The decoration for `NavigableCircuitContent`. */
  public val decoration: NavDecoration,
) {
  // Destructuring follows the argument order of NavigableCircuitContent. The host is last, so
  // callers that do not need it can leave it out.

  /** Returns [navigator]. */
  public operator fun component1(): Navigator = navigator

  /** Returns [decoration]. */
  public operator fun component2(): NavDecoration = decoration

  /** Returns [host]. */
  public operator fun component3(): PaneHost = host
}

/**
 * Creates a [PaneNavDecoration] and a navigator with a [PaneReplaceInterceptor] that share one
 * [PaneHost].
 *
 * ```kotlin
 * val panes = rememberPaneNavigation(navigator)
 * NavigableCircuitContent(panes.navigator, backStack, decoration = panes.decoration)
 * ```
 *
 * The result also destructures into the navigator, the decoration, and the host, in that order.
 *
 * Each parameter is a key of the result, so pass values that stay equal across recompositions. An
 * app that builds its own intercepting navigator can create the [PaneNavDecoration] and the
 * [PaneReplaceInterceptor] itself.
 *
 * @param navigator The navigator of the back stack that the panes render.
 * @param strategy Decides when to split and which records take the start and middle panes.
 * @param delegate Renders the single layout, and the end pane of a split layout. The default is the
 *   default decoration of the `Circuit` in the composition. If that is an [AnimatedNavDecoration],
 *   the default adds a [PaneAnimatedNavDecoratorFactory] to it.
 * @param host The state that the decoration and the interceptors share.
 * @param interceptors The interceptors of the returned navigator. To add your own, pass a list that
 *   also has a [PaneReplaceInterceptor] for [host].
 * @param enableBackHandler Sends system back to the returned navigator as a pop, so [interceptors]
 *   see it. It is off by default, because [PaneReplaceInterceptor] handles no pop and the handler
 *   stays on at the root, where it takes the back gesture from the system. Pass true if one of your
 *   [interceptors] handles a pop.
 * @param minSplitWidth The window width from which the default [window] fits two panes. The default
 *   is 840dp. A custom [window] ignores it, so pass it to [rememberPaneWindow] there.
 *
 *   ```kotlin
 *   rememberPaneNavigation(navigator, host = paneHost, minSplitWidth = 700.dp)
 *   ```
 *
 * @param window See [PaneNavDecoration].
 * @param divider See [PaneNavDecoration].
 * @param animationSpec See [PaneNavDecoration].
 * @param paneContainer See [PaneNavDecoration].
 * @param dragHandle See [PaneNavDecoration].
 */
@ExperimentalCircuitAdaptiveApi
@Composable
public fun rememberPaneNavigation(
  navigator: Navigator,
  strategy: PaneStrategy = remember { ListDetailPaneStrategy() },
  delegate: NavDecoration = rememberDefaultPaneDelegate(),
  host: PaneHost = remember { PaneHost() },
  interceptors: List<NavigationInterceptor> =
    remember(host) { listOf(PaneReplaceInterceptor(host)) },
  enableBackHandler: Boolean = false,
  minSplitWidth: Dp = DefaultMinSplitWidth,
  window: @Composable (DpSize) -> PaneWindow =
    remember(minSplitWidth) { defaultPaneWindow(minSplitWidth) },
  divider: @Composable () -> Unit = {},
  animationSpec: FiniteAnimationSpec<Float> = DefaultPaneAnimationSpec,
  paneContainer: @Composable (position: PanePosition, content: @Composable () -> Unit) -> Unit =
    { _, content ->
      content()
    },
  dragHandle: (@Composable () -> Unit)? = null,
): PaneNavigation {
  val decoration =
    remember(strategy, delegate, host, window, divider, animationSpec, paneContainer, dragHandle) {
      PaneNavDecoration(
        strategy = strategy,
        delegate = delegate,
        host = host,
        window = window,
        divider = divider,
        animationSpec = animationSpec,
        paneContainer = paneContainer,
        dragHandle = dragHandle,
      )
    }
  val paneNavigator =
    rememberInterceptingNavigator(
      navigator = navigator,
      interceptors = interceptors,
      enableBackHandler = enableBackHandler,
    )
  return remember(host, paneNavigator, decoration) {
    PaneNavigation(host = host, navigator = paneNavigator, decoration = decoration)
  }
}

// Kept for binary compatibility with 0.40.0, which had no minSplitWidth.
@Deprecated("Use the overload with minSplitWidth", level = DeprecationLevel.HIDDEN)
@ExperimentalCircuitAdaptiveApi
@Composable
public fun rememberPaneNavigation(
  navigator: Navigator,
  strategy: PaneStrategy = remember { ListDetailPaneStrategy() },
  delegate: NavDecoration = rememberDefaultPaneDelegate(),
  host: PaneHost = remember { PaneHost() },
  interceptors: List<NavigationInterceptor> =
    remember(host) { listOf(PaneReplaceInterceptor(host)) },
  enableBackHandler: Boolean = false,
  window: @Composable (DpSize) -> PaneWindow = { rememberPaneWindow(it) },
  divider: @Composable () -> Unit = {},
  animationSpec: FiniteAnimationSpec<Float> = DefaultPaneAnimationSpec,
  paneContainer: @Composable (position: PanePosition, content: @Composable () -> Unit) -> Unit =
    { _, content ->
      content()
    },
  dragHandle: (@Composable () -> Unit)? = null,
): PaneNavigation {
  return rememberPaneNavigation(
    navigator = navigator,
    strategy = strategy,
    delegate = delegate,
    host = host,
    interceptors = interceptors,
    enableBackHandler = enableBackHandler,
    minSplitWidth = DefaultMinSplitWidth,
    window = window,
    divider = divider,
    animationSpec = animationSpec,
    paneContainer = paneContainer,
    dragHandle = dragHandle,
  )
}

/**
 * The default `window` of [rememberPaneNavigation]. The caller remembers it by [minSplitWidth],
 * because a new lambda is a new key of the decoration.
 */
@OptIn(ExperimentalCircuitAdaptiveApi::class)
private fun defaultPaneWindow(minSplitWidth: Dp): @Composable (DpSize) -> PaneWindow = { size ->
  rememberPaneWindow(size, minSplitWidth = minSplitWidth)
}

/**
 * The default decoration of the `Circuit` in the composition, with the pane replace transition when
 * that decoration is the one the `Circuit` builds from its transforms and decorator factory.
 */
@OptIn(ExperimentalCircuitAdaptiveApi::class, ExperimentalCircuitApi::class)
@Composable
private fun rememberDefaultPaneDelegate(): NavDecoration {
  val circuit = checkNotNull(LocalCircuit.current) { "No Circuit in the composition" }
  return remember(circuit) {
    if (circuit.defaultNavDecoration is AnimatedNavDecoration) {
      AnimatedNavDecoration(
        animatedScreenTransforms = circuit.animatedScreenTransforms,
        decoratorFactory = PaneAnimatedNavDecoratorFactory(circuit.animatedNavDecoratorFactory),
      )
    } else {
      circuit.defaultNavDecoration
    }
  }
}
