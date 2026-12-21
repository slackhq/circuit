// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
package com.slack.circuit.foundation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import com.slack.circuit.foundation.navstack.SaveableNavStack
import com.slack.circuit.runtime.CircuitContext
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.InternalCircuitApi
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.Navigator.StateOptions
import com.slack.circuit.runtime.navigation.NavArgument
import com.slack.circuit.runtime.navigation.NavStack
import com.slack.circuit.runtime.navigation.NavStackList
import com.slack.circuit.runtime.presenter.presenterOf
import com.slack.circuit.runtime.screen.Screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, InternalCircuitApi::class)
@RunWith(ComposeUiTestRunner::class)
class NavStackObserverTest {

  @Test
  fun reportsTheInitialStackAndEachChange() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    setNavContent(testCircuit(observer), navigator, navStack)
    waitForIdle()

    navigator.goTo(TestScreen2)
    waitForIdle()
    navigator.goTo(TestScreen3)
    waitForIdle()
    navigator.backward()
    waitForIdle()
    navigator.forward()
    waitForIdle()
    navigator.pop()
    waitForIdle()
    navigator.resetRoot(TestScreen3)
    waitForIdle()

    assertEquals(
      listOf(
        "[TestScreen]",
        "TestScreen [TestScreen2]",
        "TestScreen TestScreen2 [TestScreen3]",
        "TestScreen [TestScreen2] TestScreen3",
        "TestScreen TestScreen2 [TestScreen3]",
        "TestScreen [TestScreen2]",
        "[TestScreen3]",
      ),
      observer.stacks(),
    )
    assertEquals(1, observer.hosts().size)
  }

  @Test
  fun callsThatCancelInOneFrameReportNoChange() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    setNavContent(testCircuit(observer), navigator, navStack)
    waitForIdle()

    runOnUiThread {
      navigator.goTo(TestScreen2)
      navigator.pop()
    }
    waitForIdle()

    assertEquals(listOf("[TestScreen]"), observer.stacks())
  }

  @Test
  fun restoredStackKeepsItsRecords() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    setNavContent(testCircuit(observer), navigator, navStack)
    navigator.goTo(TestScreen2)
    waitForIdle()
    val before = observer.lastKeys()

    navigator.resetRoot(TestScreen3, StateOptions(save = true, restore = true))
    waitForIdle()
    navigator.resetRoot(TestScreen, StateOptions(save = true, restore = true))
    waitForIdle()

    assertEquals(before, observer.lastKeys())
    assertEquals("TestScreen [TestScreen2]", observer.stacks().last())
  }

  @Test
  fun reportsAnEmptyStackAsNull() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    setNavContent(testCircuit(observer), navigator, navStack)
    waitForIdle()

    navStack.pop()
    waitForIdle()

    assertEquals(listOf("[TestScreen]", "empty"), observer.stacks())
  }

  @Test
  fun reportsAStackWhoseDecorationShowsNoRecord() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    setNavContent(testCircuit(observer), navigator, navStack, decoration = NoContentDecoration)
    waitForIdle()

    navigator.goTo(TestScreen2)
    waitForIdle()

    assertEquals(listOf("[TestScreen]", "TestScreen [TestScreen2]"), observer.stacks())
    assertTrue(observer.contents.isEmpty())
  }

  @Test
  fun reportsDisposalWhenTheNavigationLeavesTheComposition() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    var show by mutableStateOf(true)
    val circuit = testCircuit(observer)
    setContent {
      CircuitCompositionLocals(circuit) {
        if (show) {
          NavigableCircuitContent(
            navigator = navigator,
            navStack = navStack,
            decoration = NavigatorDefaults.EmptyDecoration,
          )
        }
      }
    }
    waitForIdle()
    observer.log.clear()

    show = false
    waitForIdle()

    // The order of the two is not defined. Record content is movable content, and Compose
    // releases it apart from the rest of the composition.
    assertEquals(setOf("dispose TestScreen", "stack disposed"), observer.log.toSet())
    assertEquals(2, observer.log.size)
  }

  @Test
  fun aNewNavStackInstanceGetsANewHost() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val first = SaveableNavStack(TestScreen)
    val second = SaveableNavStack(TestScreen2)
    var navStack by mutableStateOf(first)
    val circuit = testCircuit(observer)
    setContent {
      CircuitCompositionLocals(circuit) {
        val current = navStack
        NavigableCircuitContent(
          navigator = Navigator(current, onRootPop = {}),
          navStack = current,
          decoration = NavigatorDefaults.EmptyDecoration,
        )
      }
    }
    waitForIdle()

    navStack = second
    waitForIdle()

    val hosts = observer.hosts()
    assertEquals(2, hosts.size)
    assertTrue(hosts[0] in observer.disposedHosts)
    assertTrue(hosts[1] !in observer.disposedHosts)
  }

  @Test
  fun recordContentAndItsNestedContentReportTheHost() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    val circuit =
      Circuit.Builder()
        .addEventListenerFactory(observer)
        .addPresenter<TestScreen, TestState>(presenterOf { TestState })
        .addPresenter<TestScreen2, TestState>(presenterOf { TestState })
        .addUi<TestScreen, TestState> { _, modifier -> CircuitContent(TestScreen2, modifier) }
        .addUi<TestScreen2, TestState> { _, _ -> }
        .build()
    setNavContent(circuit, navigator, navStack)
    waitForIdle()

    val host = observer.hosts().single()
    val direct = observer.contextFor(TestScreen)
    val nested = observer.contextFor(TestScreen2)
    assertSame(host, direct.navStackHost)
    assertSame(host, nested.navStackHost)
    assertSame(direct, nested.parent)
    // The parent's record tells direct content from nested content.
    assertSame(direct.navStackRecord, nested.navStackRecord)
    assertNull(direct.parent?.navStackRecord)
  }

  @Test
  fun standaloneContentHasNoHost() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val circuit = testCircuit(observer)

    setContent { CircuitCompositionLocals(circuit) { CircuitContent(TestScreen) } }
    waitForIdle()

    assertNull(observer.contextFor(TestScreen).navStackHost)
    assertTrue(observer.changes.isEmpty())
  }

  @Test
  fun nestedNavigationReportsTheContextOfItsScreenAsParent() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val outerStack = SaveableNavStack(TestScreen)
    val innerStack = SaveableNavStack(TestScreen2)
    val circuit =
      Circuit.Builder()
        .addEventListenerFactory(observer)
        .addPresenter<TestScreen, TestState>(presenterOf { TestState })
        .addPresenter<TestScreen2, TestState>(presenterOf { TestState })
        .addUi<TestScreen, TestState> { _, modifier ->
          NavigableCircuitContent(
            navigator = Navigator(innerStack, onRootPop = {}),
            navStack = innerStack,
            modifier = modifier,
            decoration = NavigatorDefaults.EmptyDecoration,
          )
        }
        .addUi<TestScreen2, TestState> { _, _ -> }
        .build()
    setNavContent(circuit, Navigator(outerStack, onRootPop = {}), outerStack)
    waitForIdle()

    val outer = observer.changes.first { it.stack == "[TestScreen]" }
    val inner = observer.changes.first { it.stack == "[TestScreen2]" }
    assertNotSame(outer.host, inner.host)
    assertNull(outer.parent)
    assertSame(observer.contextFor(TestScreen), inner.parent)
    assertSame(inner.host, observer.contextFor(TestScreen2).navStackHost)
  }

  @Test
  fun contentEntersTheCompositionOnceAndBeforeItIsDisposed() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    setNavContent(testCircuit(observer), navigator, navStack)
    waitForIdle()

    navigator.goTo(TestScreen2)
    waitForIdle()
    navigator.pop()
    waitForIdle()

    // EmptyDecoration composes only the current record, so the root leaves on the push and is
    // created again on the pop. The order of a stack report and an enter is not defined.
    assertEquals(
      listOf(
        "create TestScreen",
        "enter TestScreen",
        "dispose TestScreen",
        "create TestScreen",
        "enter TestScreen",
      ),
      observer.log.filter { it.endsWith(" TestScreen") },
    )
    assertEquals(
      listOf("create TestScreen2", "enter TestScreen2", "dispose TestScreen2"),
      observer.log.filter { it.endsWith(" TestScreen2") },
    )
  }

  @Test
  fun everyObserverThatWasAddedReceivesTheStack() = runComposeUiTest {
    val first = RecordingNavStackObserver()
    val second = RecordingNavStackObserver()
    val plain = EventListener.Factory { _, _ -> EventListener.NONE }
    val circuit =
      Circuit.Builder()
        .addEventListenerFactory(first)
        .addEventListenerFactory(plain)
        .addStaticUi<TestScreen, CircuitUiState> { _, _ -> }
        .build()
        // The composite must keep forwarding after a round trip through a new builder.
        .newBuilder()
        .addEventListenerFactory(second)
        .build()
    val navStack = SaveableNavStack(TestScreen)
    setNavContent(circuit, Navigator(navStack, onRootPop = {}), navStack)
    waitForIdle()

    assertEquals(listOf("[TestScreen]"), first.stacks())
    assertEquals(listOf("[TestScreen]"), second.stacks())
    assertNotNull(first.contextFor(TestScreen).navStackHost)
  }

  @Test
  fun aCircuitWithAnotherFactoryDisposesAndReportsTheSameHost() = runComposeUiTest {
    val observer = RecordingNavStackObserver()
    val navStack = SaveableNavStack(TestScreen)
    val navigator = Navigator(navStack, onRootPop = {})
    val first = testCircuit(observer)
    // The observer stays, and the factory that combines it with the added one is new.
    val second = first.newBuilder().addEventListenerFactory { _, _ -> EventListener.NONE }.build()
    var circuit by mutableStateOf(first)
    setContent {
      CircuitCompositionLocals(circuit) {
        NavigableCircuitContent(
          navigator = navigator,
          navStack = navStack,
          decoration = NavigatorDefaults.EmptyDecoration,
        )
      }
    }
    waitForIdle()
    observer.log.clear()

    circuit = second
    waitForIdle()

    assertEquals(1, observer.hosts().size)
    assertEquals(observer.hosts(), observer.disposedHosts)
    assertEquals(
      listOf("create TestScreen", "stack disposed", "stack [TestScreen]"),
      observer.log.filter { it.startsWith("create") || it.startsWith("stack") },
    )
  }

  private fun androidx.compose.ui.test.ComposeUiTest.setNavContent(
    circuit: Circuit,
    navigator: Navigator,
    navStack: SaveableNavStack,
    decoration: NavDecoration = NavigatorDefaults.EmptyDecoration,
  ) {
    setContent {
      CircuitCompositionLocals(circuit) {
        NavigableCircuitContent(navigator = navigator, navStack = navStack, decoration = decoration)
      }
    }
  }

  private fun testCircuit(observer: NavStackObserver): Circuit =
    Circuit.Builder()
      .addEventListenerFactory(observer)
      .addStaticUi<TestScreen, CircuitUiState> { _, _ -> }
      .addStaticUi<TestScreen2, CircuitUiState> { _, _ -> }
      .addStaticUi<TestScreen3, CircuitUiState> { _, _ -> }
      .build()

  private data object TestState : CircuitUiState

  /** Shows nothing, so no record content is ever composed. */
  private object NoContentDecoration : NavDecoration {
    @Composable
    override fun <T : NavArgument> DecoratedContent(
      args: NavStackList<T>,
      navigator: Navigator,
      modifier: Modifier,
      content: @Composable (T) -> Unit,
    ) {}
  }

  private class StackChange(
    val host: NavStackHost,
    val parent: CircuitContext?,
    val stack: String,
    val keys: List<String>,
  )

  /** Records stack reports and content lifetimes in one log, so tests can check their order. */
  private class RecordingNavStackObserver : NavStackObserver {
    val log = mutableListOf<String>()
    val changes = mutableListOf<StackChange>()
    val disposedHosts = mutableListOf<NavStackHost>()
    val contents = mutableListOf<Pair<Screen, CircuitContext>>()

    /** The last state of each host that is not disposed. */
    private val lastStacks = mutableMapOf<NavStackHost, String>()

    /** The distinct stack states in order. A report can repeat the previous state. */
    fun stacks(): List<String> = changes.map { it.stack }

    fun hosts(): List<NavStackHost> = changes.map { it.host }.distinct()

    fun lastKeys(): List<String> = changes.last().keys

    fun contextFor(screen: Screen): CircuitContext = contents.last { it.first == screen }.second

    override fun onNavStackChanged(
      host: NavStackHost,
      parent: CircuitContext?,
      navStack: NavStackList<out NavStack.Record>?,
    ) {
      val stack = navStack?.describe() ?: "empty"
      if (lastStacks.put(host, stack) == stack) {
        return
      }
      changes += StackChange(host, parent, stack, navStack?.map { it.key }.orEmpty())
      log += "stack $stack"
    }

    override fun onNavStackDisposed(host: NavStackHost) {
      disposedHosts += host
      lastStacks -= host
      log += "stack disposed"
    }

    override fun create(screen: Screen, context: CircuitContext): EventListener {
      contents += screen to context
      log += "create $screen"
      return object : EventListener {
        override fun onEnterComposition() {
          log += "enter $screen"
        }

        override fun dispose() {
          log += "dispose $screen"
        }
      }
    }

    /** Root first, with the current record in brackets. */
    private fun NavStackList<out NavStack.Record>.describe(): String {
      val rootFirst = toList().asReversed()
      val currentIndex = backwardItems.count()
      return rootFirst
        .mapIndexed { index, record ->
          if (index == currentIndex) {
            "[${record.screen}]"
          } else {
            "${record.screen}"
          }
        }
        .joinToString(" ")
    }
  }
}
