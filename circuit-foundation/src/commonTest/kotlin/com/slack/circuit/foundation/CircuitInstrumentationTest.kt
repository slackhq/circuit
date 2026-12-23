// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.presenter.presenterOf
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuit.runtime.ui.Ui
import com.slack.circuit.runtime.ui.ui
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertIsNot
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCircuitApi::class, ExperimentalTestApi::class, InternalCircuitApi::class)
@RunWith(ComposeUiTestRunner::class)
class CircuitInstrumentationTest {
  private val log = mutableListOf<String>()
  private val instrumentation = LoggingInstrumentation("", log)

  // region CircuitContent with a given presenter and UI

  @Test
  fun givenPresenterAndUiReportToTheLocalCircuit() = runComposeUiTest {
    var shown by mutableStateOf(true)
    setCircuitContent(circuit()) {
      if (shown) {
        CircuitContent(ParentScreen, presenterOf { CountState(1) }, countUi())
      }
    }
    waitForIdle()
    shown = false
    waitForIdle()

    assertEquals(
      listOf(
        "create Parent",
        "start Parent",
        "beforePresent Parent",
        "afterPresent Parent",
        "beforeContent Parent",
        "afterContent Parent",
        "enter Parent",
        "state Parent 1",
        "dispose Parent",
      ),
      log,
    )
  }

  @Test
  fun givenPresenterAndUiAreTheParentOfNestedContent() = runComposeUiTest {
    setCircuitContent(circuit()) {
      CircuitContent(
        ParentScreen,
        presenterOf { CountState(1) },
        ui<CountState> { _, _ -> CircuitContent(ChildScreen) },
      )
    }
    waitForIdle()

    val parent = instrumentation.contexts.getValue(ParentScreen)
    assertNull(parent.parent)
    assertSame(parent, instrumentation.contexts.getValue(ChildScreen).parent)
  }

  @Test
  fun aPassedListenerReplacesTheOneOfTheLocalCircuit() = runComposeUiTest {
    val own = mutableListOf<String>()
    setCircuitContent(circuit()) {
      CircuitContent(
        ParentScreen,
        presenterOf { CountState(1) },
        countUi(),
        eventListener = remember { LoggingListener("own", own) },
      )
      CircuitContent(
        ChildScreen,
        presenterOf { CountState(1) },
        countUi(),
        eventListener = EventListener.NONE,
      )
    }
    waitForIdle()

    assertEquals(emptyList(), log)
    // The caller owns the listener, so this content does not start it or report its lifecycle.
    assertEquals(
      listOf(
        "beforePresent own",
        "afterPresent own",
        "beforeContent own",
        "afterContent own",
        "state own 1",
      ),
      own,
    )
  }

  @Test
  fun contentWithoutALocalCircuitReportsNothing() = runComposeUiTest {
    setContent { CircuitContent(ParentScreen, presenterOf { CountState(1) }, countUi()) }
    waitForIdle()
    assertEquals(emptyList(), log)
  }

  // endregion

  // region Presenters that Circuit creates

  @Test
  fun aPresenterThatAnotherPresenterResolvesIsReported() = runComposeUiTest {
    val count = mutableStateOf(1)
    var shown by mutableStateOf(true)
    val circuit =
      circuit(count) {
        // The child gets the context of the parent, as in a factory that passes its own along.
        addPresenterFactory { screen, navigator, context ->
          if (screen is ParentScreen) {
            val child = context.circuit.presenter(ChildScreen, navigator, context)
            presenterOf { child!!.present() as CountState }
          } else {
            null
          }
        }
      }
    setCircuitContent(circuit) {
      if (shown) {
        CircuitContent(ParentScreen)
      }
    }
    waitForIdle()

    assertEquals(
      listOf(
        "beforePresent Parent",
        "createPresenter Child",
        "start Child",
        "beforePresent Child",
        "afterPresent Child",
        "afterPresent Parent",
      ),
      log.presenterEvents(),
    )
    assertEquals(listOf("state Child 1", "state Parent 1"), log.filter { it.startsWith("state") })
    // The child belongs to the content whose presenter runs it.
    assertSame(
      instrumentation.contexts.getValue(ParentScreen),
      instrumentation.presenterParents.getValue(ChildScreen),
    )

    log.clear()
    count.value = 2
    waitForIdle()
    assertEquals(
      listOf(
        "beforePresent Parent",
        "beforePresent Child",
        "afterPresent Child",
        "afterPresent Parent",
      ),
      log.presenterEvents(),
    )

    log.clear()
    shown = false
    waitForIdle()
    assertEquals(setOf("dispose Child", "dispose Parent"), log.toSet())
  }

  @Test
  fun aPresenterThatContentRunsIsReportedOnce() = runComposeUiTest {
    val circuit = circuit()
    setCircuitContent(circuit) {
      CircuitContent(ChildScreen)
      @Suppress("UNCHECKED_CAST")
      val presenter =
        remember { circuit.presenter(ParentScreen, Navigator.NoOp) } as Presenter<CountState>
      CircuitContent(ParentScreen, presenter, countUi())
    }
    waitForIdle()

    assertEquals(
      listOf(
        "beforePresent Child",
        "afterPresent Child",
        "beforePresent Parent",
        "afterPresent Parent",
      ),
      log.filter { "Present " in it },
    )
    assertEquals(emptyList(), log.filter { it.startsWith("createPresenter") })
  }

  @Test
  fun aPresenterKeepsItsNonPausableMarker() {
    val circuit =
      Circuit.Builder()
        .addEventListenerFactory(instrumentation)
        .addPresenter<ParentScreen, CountState>(NonPausableCountPresenter)
        .addPresenter<ChildScreen, CountState>(presenterOf { CountState(1) })
        .build()

    val nonPausable = circuit.presenter(ParentScreen, Navigator.NoOp)
    assertNotSame(NonPausableCountPresenter, nonPausable)
    assertIs<NonPausablePresenter<*>>(nonPausable)
    assertIsNot<NonPausablePresenter<*>>(circuit.presenter(ChildScreen, Navigator.NoOp))
  }

  @Test
  fun aCircuitWithoutInstrumentationReturnsThePresenterAsIs() {
    val plain = EventListener.Factory { _, _ -> EventListener.NONE }
    val other = EventListener.Factory { _, _ -> EventListener.NONE }
    val builder =
      Circuit.Builder().addPresenter<ParentScreen, CountState>(NonPausableCountPresenter)

    assertSame(NonPausableCountPresenter, builder.build().presenter(ParentScreen, Navigator.NoOp))
    // Two factories make a composite, which must not count as instrumentation on its own.
    val listened = builder.addEventListenerFactory(plain).addEventListenerFactory(other).build()
    assertSame(NonPausableCountPresenter, listened.presenter(ParentScreen, Navigator.NoOp))
  }

  @Test
  fun anInstrumentedPresenterThatIsInstrumentedAgainReportsTheNewSourceOnce() = runComposeUiTest {
    val presenter = presenterOf { CountState(1) }.traced("first").traced("second")
    setCircuitContent(circuit()) { presenter.present() }
    waitForIdle()

    assertEquals(
      listOf(
        "createPresenter second",
        "start second",
        "beforePresent second",
        "afterPresent second",
      ),
      log.presenterEvents(),
    )
  }

  // endregion

  // region InstrumentedContent

  @Test
  fun instrumentedContentIsTheParentOfNestedContent() = runComposeUiTest {
    var shown by mutableStateOf(true)
    setCircuitContent(circuit()) {
      if (shown) {
        InstrumentedContent("overlay") { listener ->
          listener.onBeforeContent()
          CircuitContent(ChildScreen)
          listener.onAfterContent()
        }
      }
    }
    waitForIdle()

    assertEquals(
      listOf("createContent overlay", "start overlay", "beforeContent overlay", "create Child"),
      log.take(4),
    )
    assertSame(
      instrumentation.contexts.getValue("overlay"),
      instrumentation.contexts.getValue(ChildScreen).parent,
    )

    log.clear()
    shown = false
    waitForIdle()
    assertEquals(setOf("dispose overlay", "dispose Child"), log.toSet())
  }

  @Test
  fun instrumentedContentRunsWithoutInstrumentation() = runComposeUiTest {
    val listeners = mutableListOf<EventListener>()
    setContent {
      InstrumentedContent("no circuit") { listeners += it }
      CircuitCompositionLocals(Circuit.Builder().build()) {
        InstrumentedContent("no instrumentation") { listeners += it }
      }
    }
    waitForIdle()
    assertEquals(listOf(EventListener.NONE, EventListener.NONE), listeners)
  }

  @Test
  fun theFirstInstrumentationBracketsTheOthersAroundAShowCall() = runTest {
    val circuit =
      Circuit.Builder()
        .addEventListenerFactory(LoggingInstrumentation("a:", log))
        .addEventListenerFactory(EventListener.Factory { _, _ -> EventListener.NONE })
        .addEventListenerFactory(LoggingInstrumentation("b:", log))
        .build()

    assertEquals("result", circuit.instrumentedShow("overlay") { "result" })
    assertEquals(
      listOf("show a:overlay", "show b:overlay", "shown b:overlay", "shown a:overlay"),
      log,
    )

    assertEquals("result", Circuit.Builder().build().instrumentedShow("overlay") { "result" })
  }

  // endregion

  @Test
  fun everyInstrumentationIsReportedToAndOtherFactoriesAreNot() = runComposeUiTest {
    val plainScreens = mutableListOf<Screen>()
    val circuit =
      circuit()
        .newBuilder()
        .addEventListenerFactory { screen, _ ->
          plainScreens += screen
          EventListener.NONE
        }
        .addEventListenerFactory(LoggingInstrumentation("2:", log))
        .build()
    assertEquals(3, circuit.eventListenerFactories.size)
    setCircuitContent(circuit) {
      InstrumentedContent("overlay") { listener ->
        listener.onBeforeContent()
        listener.onAfterContent()
      }
    }
    waitForIdle()

    assertEquals(emptyList(), plainScreens)
    assertEquals(
      listOf(
        "createContent overlay",
        "createContent 2:overlay",
        "start overlay",
        "start 2:overlay",
        "beforeContent overlay",
        "beforeContent 2:overlay",
        // Events that end work arrive in reverse order.
        "afterContent 2:overlay",
        "afterContent overlay",
        "enter overlay",
        "enter 2:overlay",
      ),
      log,
    )
  }

  private fun circuit(
    count: State<Int> = mutableStateOf(1),
    first: Circuit.Builder.() -> Unit = {},
  ): Circuit =
    Circuit.Builder()
      .apply(first)
      .addPresenterFactory { _, _, _ -> presenterOf { CountState(count.value) } }
      .addUiFactory { _, _ -> countUi() }
      .addEventListenerFactory(instrumentation)
      .build()

  private fun ComposeUiTest.setCircuitContent(circuit: Circuit, content: @Composable () -> Unit) {
    setContent { CircuitCompositionLocals(circuit) { content() } }
  }
}

/** Drops the events that say nothing about presenters. */
private fun List<String>.presenterEvents(): List<String> = filter {
  "Present" in it || it.startsWith("start") && !it.endsWith("Parent")
}

private data object ParentScreen : Screen

private data object ChildScreen : Screen

private data class CountState(val count: Int) : CircuitUiState

private fun countUi(): Ui<CountState> = ui { _, _ -> }

private object NonPausableCountPresenter : NonPausablePresenter<CountState> {
  @Composable override fun present(): CountState = CountState(1)
}

/** Writes every event to [log] with the name of its source, and keeps the contexts it gets. */
@OptIn(InternalCircuitApi::class)
private class LoggingInstrumentation(
  private val prefix: String,
  private val log: MutableList<String>,
) : CircuitInstrumentation {
  val contexts = mutableMapOf<Any, CircuitContext>()

  override fun create(screen: Screen, context: CircuitContext) = log("create", screen, context)

  override fun createForContent(source: Any, context: CircuitContext) =
    log("createContent", source, context)

  /** The parent that each presenter was created with, by its source. */
  val presenterParents = mutableMapOf<Any, CircuitContext?>()

  override fun createForPresenter(source: Any, parent: CircuitContext?): EventListener {
    presenterParents[source] = parent
    return log("createPresenter", source, context = null)
  }

  override suspend fun <Result> traceShow(source: Any, show: suspend () -> Result): Result {
    log += "show $prefix$source"
    return show().also { log += "shown $prefix$source" }
  }

  private fun log(event: String, source: Any, context: CircuitContext?): EventListener {
    context?.let { contexts[source] = it }
    val name = prefix + source.toString().removeSuffix("Screen")
    log += "$event $name"
    return LoggingListener(name, log)
  }
}

private class LoggingListener(
  private val name: String,
  private val log: MutableList<String>,
) : EventListener {
  override fun start() {
    log += "start $name"
  }

  @InternalCircuitApi
  override fun onEnterComposition() {
    log += "enter $name"
  }

  override fun onBeforePresent() {
    log += "beforePresent $name"
  }

  override fun onAfterPresent() {
    log += "afterPresent $name"
  }

  override fun onBeforeContent() {
    log += "beforeContent $name"
  }

  override fun onAfterContent() {
    log += "afterContent $name"
  }

  override fun onState(state: CircuitUiState) {
    log += "state $name ${(state as CountState).count}"
  }

  override fun dispose() {
    log += "dispose $name"
  }
}
