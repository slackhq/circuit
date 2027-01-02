// Copyright (C) 2022 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.TextStyle
import com.slack.circuit.foundation.animation.AnimatedNavDecoration
import com.slack.circuit.foundation.animation.AnimatedNavDecorator
import com.slack.circuit.foundation.animation.AnimatedScreenTransform
import com.slack.circuit.foundation.backstack.ViewModelNavStackRecordLocalProvider
import com.slack.circuit.foundation.navstack.NavStackRecordLocalProvider
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.CircuitSaver
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.screen.StaticScreen
import com.slack.circuit.runtime.ui.Ui
import com.slack.circuit.runtime.ui.ui
import kotlin.reflect.KClass

/**
 * [Circuit] adapts [presenter factories][Presenter.Factory] to their corresponding
 * [ui factories][Ui.Factory] using [screens][Screen]. Create instances using [the Builder]
 * [Builder] and create new [CircuitContent] with it to run presenter/UI pairings.
 *
 * ## Construction
 *
 * Construction of [Circuit] instances is done using [the Builder] [Builder].
 *
 * ```kotlin
 * val circuit = Circuit.Builder()
 *     .addUiFactory(AddFavoritesUiFactory())
 *     .addPresenterFactory(AddFavoritesPresenterFactory())
 *     .build()
 * ```
 *
 * ## Usage
 *
 * These instances can then be used with the composable [CircuitContent] functions to run
 * presenter/UI pairings for individual [screens][Screen].
 *
 * Circuit instances are consumed within these composable functions via the
 * [CircuitCompositionLocals] CompositionLocalProvider.
 *
 * ```kotlin
 * CircuitCompositionLocals(circuit) {
 *   CircuitContent(AddFavoritesScreen())
 * }
 * ```
 *
 * If using navigation, use `NavigableCircuitContent` instead.
 *
 * ```kotlin
 * CircuitCompositionLocals(circuit) {
 *   val backStack = rememberSaveableBackStack(root = HomeScreen)
 *   val navigator = rememberCircuitNavigator(backStack, ::onBackPressed)
 *   NavigableCircuitContent(navigator, backStack)
 * }
 * ```
 *
 * @see CircuitContent
 * @see `rememberCircuitNavigator`
 * @see `NavigableCircuitContent`
 */
@Immutable
public class Circuit private constructor(builder: Builder) {
  private val uiFactories: List<Ui.Factory> = builder.uiFactories.toList()
  private val presenterFactories: List<Presenter.Factory> = builder.presenterFactories.toList()
  public val onUnavailableContent: (@Composable (screen: Screen, modifier: Modifier) -> Unit) =
    builder.onUnavailableContent
  @ExperimentalCircuitApi
  public val animatedScreenTransforms: Map<KClass<out Screen>, AnimatedScreenTransform> =
    builder.animatedScreenTransforms.toMap()
  public val animatedNavDecoratorFactory: AnimatedNavDecorator.Factory =
    builder.animatedNavDecoratorFactory

  @OptIn(ExperimentalCircuitApi::class)
  public val defaultNavDecoration: NavDecoration =
    builder.defaultNavDecoration
      ?: AnimatedNavDecoration(
        animatedScreenTransforms = animatedScreenTransforms,
        decoratorFactory = animatedNavDecoratorFactory,
      )

  internal val eventListenerFactory: EventListener.Factory? = builder.eventListenerFactory

  /** The [eventListenerFactory], if it or one of its parts is a [CircuitInstrumentation]. */
  @OptIn(InternalCircuitApi::class)
  internal val instrumentation: CircuitInstrumentation? = eventListenerFactory?.asInstrumentation()

  /**
   * If enabled, presenters will be "paused" when inactive on the back stack and cache their last
   * emitted state.
   *
   * @see NonPausablePresenter
   * @see RecordLifecycle
   * @see presentWithLifecycle
   * @see pausableState
   */
  public val presentWithLifecycle: Boolean = builder.presentWithLifecycle

  /**
   * If enabled, `NavigationEventHandler` use in Circuit will be disabled when no
   * `NavigationEventDispatcherOwner` is present.
   */
  public val lenientNavigationEventDispatcherOwner: Boolean =
    builder.lenientNavigationEventDispatcherOwner

  public val navStackLocalProviders: List<NavStackRecordLocalProvider<NavStack.Record>> =
    builder.navStackLocalProviders.toList()

  /**
   * An optional app-configured [CircuitSaver].
   *
   * [CircuitCompositionLocals] provides this when no explicit saver is supplied. If no saver or
   * saver transform is configured, it uses an inherited saver or creates a registry-backed saver
   * with [rememberDefaultCircuitSaver].
   */
  public val circuitSaver: CircuitSaver? = builder.circuitSaver

  /**
   * An optional app-configured transform applied to the inherited or registry-backed fallback
   * [CircuitSaver].
   *
   * [CircuitCompositionLocals] applies this when no explicit saver is supplied. At most one of this
   * and [circuitSaver] is non-null.
   */
  internal val circuitSaverTransform: ((CircuitSaver) -> CircuitSaver)? =
    builder.circuitSaverTransform

  /**
   * Returns a presenter for [screen], or null if no factory has one.
   *
   * If a tracer such as `circuitx-tracing` is installed, the result wraps the presenter and reports
   * its [Presenter.present] calls. A presenter that runs the presenters of other screens then needs
   * no code of its own to trace them.
   */
  @OptIn(ExperimentalCircuitApi::class, InternalCircuitApi::class)
  public fun presenter(
    screen: Screen,
    navigator: Navigator,
    context: CircuitContext = CircuitContext(null).also { it.circuit = this },
  ): Presenter<*>? {
    val presenter = nextPresenter(null, screen, navigator, context)
    return if (instrumentation == null) {
      presenter
    } else {
      presenter?.traced(screen)
    }
  }

  public fun nextPresenter(
    skipPast: Presenter.Factory?,
    screen: Screen,
    navigator: Navigator,
    context: CircuitContext,
  ): Presenter<*>? {
    val start = presenterFactories.indexOf(skipPast) + 1
    for (i in start until presenterFactories.size) {
      val presenter = presenterFactories[i].create(screen, navigator, context)
      if (presenter != null) {
        return presenter
      }
    }

    // If it's static, gracefully fall back and return a stateless presenter and assume this is a
    // UI-only screen. We still try giving other presenter factories
    if (screen is StaticScreen) {
      return statelessPresenter<CircuitUiState>()
    }

    return null
  }

  @OptIn(InternalCircuitApi::class)
  public fun ui(
    screen: Screen,
    context: CircuitContext = CircuitContext(null).also { it.circuit = this },
  ): Ui<*>? {
    return nextUi(null, screen, context)
  }

  public fun nextUi(skipPast: Ui.Factory?, screen: Screen, context: CircuitContext): Ui<*>? {
    val start = uiFactories.indexOf(skipPast) + 1
    for (i in start until uiFactories.size) {
      val ui = uiFactories[i].create(screen, context)
      if (ui != null) {
        return ui
      }
    }

    return null
  }

  public fun newBuilder(): Builder = Builder(this)

  public class Builder() {
    public val uiFactories: MutableList<Ui.Factory> = mutableListOf()
    public val presenterFactories: MutableList<Presenter.Factory> = mutableListOf()

    @ExperimentalCircuitApi
    public val animatedScreenTransforms: MutableMap<KClass<out Screen>, AnimatedScreenTransform> =
      mutableMapOf()

    public var onUnavailableContent: (@Composable (screen: Screen, modifier: Modifier) -> Unit) =
      UnavailableContent
      private set

    public var defaultNavDecoration: NavDecoration? = null
      private set

    public var eventListenerFactory: EventListener.Factory? = null
      private set

    public var animatedNavDecoratorFactory: AnimatedNavDecorator.Factory =
      NavigatorDefaults.DefaultDecoratorFactory
      private set

    public var presentWithLifecycle: Boolean = true
      private set

    public var lenientNavigationEventDispatcherOwner: Boolean = true
      private set

    public var circuitSaver: CircuitSaver? = null
      private set

    internal var circuitSaverTransform: ((CircuitSaver) -> CircuitSaver)? = null
      private set

    public val navStackLocalProviders: MutableList<NavStackRecordLocalProvider<NavStack.Record>> =
      mutableListOf(ViewModelNavStackRecordLocalProvider)

    @OptIn(ExperimentalCircuitApi::class)
    internal constructor(circuit: Circuit) : this() {
      uiFactories.addAll(circuit.uiFactories)
      presenterFactories.addAll(circuit.presenterFactories)
      animatedScreenTransforms.putAll(circuit.animatedScreenTransforms)
      animatedNavDecoratorFactory = circuit.animatedNavDecoratorFactory
      eventListenerFactory = circuit.eventListenerFactory
      presentWithLifecycle = circuit.presentWithLifecycle
      lenientNavigationEventDispatcherOwner = circuit.lenientNavigationEventDispatcherOwner
      circuitSaver = circuit.circuitSaver
      circuitSaverTransform = circuit.circuitSaverTransform
      navStackLocalProviders.clear()
      navStackLocalProviders.addAll(circuit.navStackLocalProviders)
      // Carry over a custom NavDecoration if one was provided, otherwise use AnimatedNavDecoration
      if (circuit.defaultNavDecoration !is AnimatedNavDecoration) {
        defaultNavDecoration = circuit.defaultNavDecoration
      }
    }

    public inline fun <reified S : Screen, UiState : CircuitUiState> addUi(
      crossinline content: @Composable (state: UiState, modifier: Modifier) -> Unit
    ): Builder = apply {
      addUiFactory { screen, _ ->
        if (screen is S) {
          ui<UiState> { state, modifier -> content(state, modifier) }
        } else {
          null
        }
      }
    }

    /**
     * Adds a static UI that does not require a presenter. This is useful for screens that do not
     * have computed state. They can either be stateless or use the given [screen][S] as an input
     * for its state.
     *
     * When this is used, no corresponding [Presenter] needs to be added. Internally, an inert one
     * is created for linking purposes but is never used.
     */
    public inline fun <reified S : Screen, UiState : CircuitUiState> addStaticUi(
      crossinline content: @Composable (screen: S, modifier: Modifier) -> Unit
    ): Builder = apply {
      addUiFactory { screen, _ ->
        if (screen is S) {
          ui<UiState> { _, modifier -> content(screen, modifier) }
        } else {
          null
        }
      }
    }

    public fun addUiFactory(factory: Ui.Factory): Builder = apply { uiFactories.add(factory) }

    public fun addUiFactory(vararg factory: Ui.Factory): Builder = apply {
      for (f in factory) {
        uiFactories.add(f)
      }
    }

    public fun addUiFactories(factories: Iterable<Ui.Factory>): Builder = apply {
      uiFactories.addAll(factories)
    }

    public inline fun <reified S : Screen, UiState : CircuitUiState> addPresenter(
      crossinline factory:
        (screen: S, navigator: Navigator, context: CircuitContext) -> Presenter<UiState>
    ): Builder = apply {
      addPresenterFactory { screen, navigator, context ->
        if (screen is S) {
          factory(screen, navigator, context)
        } else {
          null
        }
      }
    }

    public inline fun <reified S : Screen, UiState : CircuitUiState> addPresenter(
      presenter: Presenter<UiState>
    ): Builder = apply {
      addPresenterFactory { screen, _, _ ->
        if (screen is S) {
          presenter
        } else {
          null
        }
      }
    }

    public fun addPresenterFactory(factory: Presenter.Factory): Builder = apply {
      presenterFactories.add(factory)
    }

    public fun addPresenterFactory(vararg factory: Presenter.Factory): Builder = apply {
      for (f in factory) {
        presenterFactories.add(f)
      }
    }

    public fun addPresenterFactories(factories: Iterable<Presenter.Factory>): Builder = apply {
      presenterFactories.addAll(factories)
    }

    public fun addNavStackRecordLocalProvider(
      provider: NavStackRecordLocalProvider<NavStack.Record>
    ): Builder = apply { navStackLocalProviders.add(provider) }

    public fun addNavStackRecordLocalProvider(
      vararg providers: NavStackRecordLocalProvider<NavStack.Record>
    ): Builder = apply {
      for (p in providers) {
        navStackLocalProviders.add(p)
      }
    }

    public fun addBackStackRecordLocalProviders(
      providers: Iterable<NavStackRecordLocalProvider<NavStack.Record>>
    ): Builder = apply { navStackLocalProviders.addAll(providers) }

    public fun clearNavStackRecordLocalProviders(): Builder = apply {
      navStackLocalProviders.clear()
    }

    public fun setAnimatedNavDecoratorFactory(
      decoratorFactory: AnimatedNavDecorator.Factory
    ): Builder = apply { animatedNavDecoratorFactory = decoratorFactory }

    @ExperimentalCircuitApi
    public fun addAnimatedScreenTransform(
      screen: KClass<out Screen>,
      animatedNavigationTransform: AnimatedScreenTransform,
    ): Builder = apply { animatedScreenTransforms[screen] = animatedNavigationTransform }

    @ExperimentalCircuitApi
    public fun addAnimatedScreenTransforms(
      vararg pairs: Pair<KClass<out Screen>, AnimatedScreenTransform>
    ): Builder = apply { animatedScreenTransforms.putAll(pairs) }

    @ExperimentalCircuitApi
    public fun addAnimatedScreenTransforms(
      transforms: Map<KClass<out Screen>, AnimatedScreenTransform>
    ): Builder = apply { animatedScreenTransforms.putAll(transforms) }

    public fun setOnUnavailableContent(
      content: @Composable (screen: Screen, modifier: Modifier) -> Unit
    ): Builder = apply { onUnavailableContent = content }

    public fun setDefaultNavDecoration(decoration: NavDecoration?): Builder = apply {
      defaultNavDecoration = decoration
    }

    /**
     * Sets [factory] as the only event listener factory. This replaces every factory that
     * [addEventListenerFactory] added.
     */
    public fun eventListenerFactory(factory: EventListener.Factory): Builder = apply {
      eventListenerFactory = factory
    }

    /**
     * Adds [factory] and keeps the event listener factories that are already set. Adding the same
     * instance again does nothing.
     *
     * The listener of each factory receives every event. Events that start work, such as
     * [EventListener.onBeforePresent], reach the listeners in the order their factories were added.
     * Events that end work, such as [EventListener.onAfterPresent] and [EventListener.dispose],
     * reach them in reverse order.
     */
    public fun addEventListenerFactory(factory: EventListener.Factory): Builder = apply {
      eventListenerFactory = eventListenerFactory?.plus(factory) ?: factory
    }

    public fun presentWithLifecycle(enable: Boolean = true): Builder = apply {
      presentWithLifecycle = enable
    }

    public fun lenientNavigationEventDispatcherOwner(lenient: Boolean = true): Builder = apply {
      lenientNavigationEventDispatcherOwner = lenient
    }

    /**
     * Sets the app-configured [CircuitSaver] used by [CircuitCompositionLocals]. Clears any
     * transform set with the transform overload.
     */
    public fun setCircuitSaver(circuitSaver: CircuitSaver?): Builder = apply {
      this.circuitSaver = circuitSaver
      this.circuitSaverTransform = null
    }

    /**
     * Sets a transform that combines the inherited or registry-backed fallback [CircuitSaver] with
     * app-configured savers:
     * ```kotlin
     * setCircuitSaver { fallbackSaver ->
     *   serializableSaver + fallbackSaver
     * }
     * ```
     *
     * The transform must preserve compatible saved formats, registrations, and delegate order
     * across restoration.
     *
     * Clears any saver set with the static overload.
     */
    public fun setCircuitSaver(transform: (CircuitSaver) -> CircuitSaver): Builder = apply {
      this.circuitSaver = null
      this.circuitSaverTransform = transform
    }

    public fun build(): Circuit {
      return Circuit(this)
    }
  }
}

private val UnavailableContent: @Composable (screen: Screen, modifier: Modifier) -> Unit =
  { screen, modifier ->
    if (LocalInspectionMode.current) {
      // In previews/tests, use a plainer placeholder
      BasicText(
        text = "⚡️CircuitScreen(${screen::class.simpleName})",
        modifier = modifier.background(Color.Gray),
        style = TextStyle(color = Color.Black),
      )
    } else {
      BasicText(
        text = "Route not available: $screen",
        modifier = modifier.background(Color.Red),
        style = TextStyle(color = Color.Yellow),
      )
    }
  }

/** The [Circuit] used in this context. */
public var CircuitContext.circuit: Circuit
  get() = checkNotNull(tag())
  set(value) {
    putTag(value)
  }
