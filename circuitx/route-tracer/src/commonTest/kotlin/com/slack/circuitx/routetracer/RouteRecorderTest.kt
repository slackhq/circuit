// Copyright (C) 2026 Slack Technologies, LLC
// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalCircuitApi::class)

package com.slack.circuitx.routetracer

import com.slack.circuit.runtime.ExperimentalCircuitApi
import com.slack.circuit.runtime.screen.Screen
import com.slack.circuitx.routetracer.RouteTransition.Kind
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class RouteRecorderTest {

  // region Live routes

  private fun assertRoute(start: String, next: String, kind: Kind?, path: String) {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, start)
    val before = recorder.snapshot()
    recorder.report(host, next)
    val after = recorder.snapshot()
    if (kind == null) {
      assertEquals(before.events.size, after.events.size, "$start -> $next emits no event")
      assertEquals(before.transitions.size, after.transitions.size)
    } else {
      assertEquals(before.transitions.size + 1, after.transitions.size, "$start -> $next")
      assertEquals(kind, after.transitions.last().kind, "$start -> $next")
    }
    assertEquals(path, recorder.current.value.toPathString())
    assertEquals(recorder.current.value.dump(), after.current.dump())
  }

  @Test fun goTo() = assertRoute("A [B]", "A B [C]", Kind.Push, "A > B > C")

  @Test fun pop() = assertRoute("A B [C]", "A [B]", Kind.Pop, "A > B")

  @Test fun popUntilRoot() = assertRoute("A B [C]", "[A]", Kind.Pop, "A")

  @Test fun backward() = assertRoute("A B [C]", "A [B] C", Kind.Backward, "A > B")

  @Test fun forward() = assertRoute("A [B] C", "A B [C]", Kind.Forward, "A > B > C")

  @Test fun goToDropsForwardHistory() = assertRoute("A [B] C", "A B [D]", Kind.Push, "A > B > D")

  @Test fun popThenGoToInOneFrame() = assertRoute("A [B]", "A [D]", Kind.Replace, "A > D")

  @Test fun resetRoot() = assertRoute("A B [C]", "[X]", Kind.Reset, "X")

  @Test fun sameStateEmitsNothing() = assertRoute("A [B]", "A [B]", null, "A > B")

  @Test
  fun firstStateIsInitial() {
    val recorder = testRecorder()
    recorder.report(Any(), "[A]")

    val trace = recorder.snapshot()
    val transition = trace.transitions.single()
    // The event carries its transition, so a listener needs no snapshot to read it.
    assertSame(transition, (trace.events.single() as RouteEvent.StackUpdated).transition)
    assertEquals(Kind.Initial, transition.kind)
    assertNull(transition.from)
    assertEquals("A", transition.to?.screen?.name)
  }

  @Test
  fun emptyStackHasNoCurrentRecord() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    recorder.report(host, "")

    assertEquals(Kind.Other, recorder.lastKind())
    assertEquals("(empty)", recorder.current.value.toPathString())
    assertNull((recorder.current.value.roots.single() as RouteStack).currentIndex)
  }

  @Test
  fun aTabThatIsRestoredKeepsItsRecordIds() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "Home [Detail]")
    val before = recorder.current.value.dump()

    recorder.report(host, "[Other]")
    assertEquals(Kind.Reset, recorder.lastKind())
    recorder.report(host, "Home [Detail]")

    assertEquals(Kind.Reset, recorder.lastKind())
    assertEquals(before, recorder.current.value.dump())
  }

  @Test
  fun stackRemovalEndsItsRoute() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    recorder.stackDisposed(host)

    val transition = recorder.snapshot().transitions.last()
    assertEquals("A", transition.from?.screen?.name)
    assertNull(transition.to)
    assertEquals("(none)", recorder.current.value.toPathString())
  }

  @Test
  fun siblingStacksWithEqualKeysGetDifferentIds() {
    val recorder = testRecorder()
    recorder.report(Any(), "[A]")
    recorder.report(Any(), "[A]")

    val (first, second) = recorder.current.value.roots.map { it.children.single().id }
    assertNotEquals(first, second)
    assertEquals("A | A", recorder.current.value.toPathString())
  }

  // endregion

  // region Content

  @Test
  fun contentAndStackCanArriveInEitherOrder() {
    val stackFirst = testRecorder()
    val contentFirst = testRecorder()
    val host = Any()

    stackFirst.report(host, "[A]")
    stackFirst.compose(host, "A")

    contentFirst.compose(host, "A")
    assertEquals("", contentFirst.current.value.dump(), "content waits for its stack")
    contentFirst.report(host, "[A]")

    assertEquals(stackFirst.current.value.dump(), contentFirst.current.value.dump())
    assertEquals(
      """
      stack s1
        * A (Composed)
      """
        .trimIndent() + "\n",
      contentFirst.current.value.shape(),
    )
  }

  @Test
  fun nestedContentAndStacksAttachUnderTheirScreen() {
    val recorder = testRecorder()
    val outer = Any()
    val inner = Any()
    recorder.report(outer, "[Home]")
    val home = recorder.compose(outer, "Home")
    val pane = recorder.composeNested("Pane", home)
    recorder.composeNested("Badge", pane)
    recorder.report(inner, "List [Detail]", parent = home)
    recorder.compose(inner, "Detail")

    assertEquals(
      """
      stack s1
        * Home (Composed)
          content Pane
            content Badge
          stack s2
            - List (NotComposed)
            * Detail (Composed)
      """
        .trimIndent() + "\n",
      recorder.current.value.shape(),
    )
    assertEquals("Home [Pane [Badge], List > Detail]", recorder.current.value.toPathString())
  }

  @Test
  fun childrenWaitForParentsInAnyOrder() {
    val ordered = testRecorder()
    val reversed = testRecorder()
    val outer = Any()
    val inner = Any()

    ordered.report(outer, "[Home]")
    val home = ordered.compose(outer, "Home")
    val pane = ordered.composeNested("Pane", home)
    ordered.report(inner, "[Detail]", parent = pane)
    ordered.compose(inner, "Detail")

    // The same content, reported leaf first.
    val home2 = reversed.stageRecordContent(outer, "Home", NamedScreen("Home"))
    val pane2 = reversed.stageContent(NamedScreen("Pane"), home2)
    val detail2 = reversed.stageRecordContent(inner, "Detail", NamedScreen("Detail"))
    reversed.enter(detail2)
    reversed.report(inner, "[Detail]", parent = pane2)
    reversed.enter(pane2)
    reversed.enter(home2)
    assertEquals("", reversed.current.value.dump())
    reversed.report(outer, "[Home]")

    assertEquals(ordered.current.value.dump(), reversed.current.value.dump())
    // Each event had its parent in the tree, so a replay gives the same tree.
    assertEquals(reversed.current.value.dump(), reversed.snapshot().current.dump())
  }

  @Test
  fun waitingContentThatIsDisposedIsDropped() {
    val recorder = testRecorder()
    val host = Any()
    val token = recorder.compose(host, "A")
    recorder.dispose(token)
    recorder.report(host, "[A]")

    // Nothing used the host after the disposal, so the report starts a new stack.
    assertEquals("stack s2\n  * A (NotComposed)\n", recorder.current.value.shape())
  }

  @Test
  fun standaloneContentIsARoot() {
    val recorder = testRecorder()
    val token = recorder.composeNested("Sheet", parent = null)
    assertEquals("content Sheet\n", recorder.current.value.shape())

    recorder.dispose(token)
    assertEquals("", recorder.current.value.dump())
  }

  @Test
  fun unavailableContentIsMarked() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    val token = recorder.stageRecordContent(host, "A", NamedScreen("A"))
    recorder.markUnavailable(token)
    recorder.enter(token)
    val nested = recorder.stageContent(NamedScreen("B"), token)
    recorder.markUnavailable(nested)
    recorder.enter(nested)

    assertEquals(
      "stack s1\n  * A (Unavailable)\n    content B (Unavailable)\n",
      recorder.current.value.shape(),
    )
  }

  @Test
  fun aRecordWhoseContentLeavesStaysInTheStack() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    val a = recorder.compose(host, "A")
    recorder.composeNested("Pane", a)
    recorder.report(host, "A [B]")
    recorder.compose(host, "B")
    recorder.dispose(a)

    assertEquals(
      "stack s1\n  - A (NotComposed)\n  * B (Composed)\n",
      recorder.current.value.shape(),
    )
  }

  // endregion

  // region Outgoing records

  @Test
  fun aPoppedRecordThatStillComposesIsOutgoing() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "A [B]")
    recorder.compose(host, "A")
    val b = recorder.compose(host, "B")
    recorder.composeNested("Pane", b)

    recorder.report(host, "[A]")
    assertEquals(
      """
      stack s1
        * A (Composed)
        ~ B (Composed)
          content Pane
      """
        .trimIndent() + "\n",
      recorder.current.value.shape(),
    )
    assertEquals("A", recorder.current.value.toPathString())

    recorder.dispose(b)
    assertEquals("stack s1\n  * A (Composed)\n", recorder.current.value.shape())
  }

  @Test
  fun aPoppedRecordThatDoesNotComposeIsRemoved() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "A [B]")
    recorder.report(host, "[A]")

    assertEquals("stack s1\n  * A (NotComposed)\n", recorder.current.value.shape())
  }

  @Test
  fun anOutgoingRecordThatReturnsKeepsItsContent() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "A [B]")
    val b = recorder.compose(host, "B")
    recorder.composeNested("Pane", b)
    val composed = recorder.current.value.dump()

    recorder.report(host, "[A]")
    recorder.report(host, "A [B]")

    assertEquals(composed, recorder.current.value.dump())
  }

  @Test
  fun aSecondNavigationDuringAnExitKeepsTheOutgoingRecord() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "A [B]")
    val b = recorder.compose(host, "B")
    recorder.report(host, "[A]")
    recorder.report(host, "A [C]")
    recorder.compose(host, "C")

    assertEquals(
      """
      stack s1
        - A (NotComposed)
        * C (Composed)
        ~ B (Composed)
      """
        .trimIndent() + "\n",
      recorder.current.value.shape(),
    )

    recorder.dispose(b)
    assertEquals(
      "stack s1\n  - A (NotComposed)\n  * C (Composed)\n",
      recorder.current.value.shape(),
    )
    assertEquals(
      listOf(Kind.Initial, Kind.Pop, Kind.Push),
      recorder.snapshot().transitions.map { it.kind },
    )
  }

  // endregion

  // region Replaced listeners

  @Test
  fun aReplacedListenerEmitsNothingInEitherOrder() {
    for (disposeFirst in listOf(true, false)) {
      val recorder = testRecorder()
      val host = Any()
      recorder.report(host, "[A]")
      val old = recorder.compose(host, "A")
      recorder.composeNested("Pane", old)
      val before = recorder.snapshot()
      val treeBefore = recorder.current.value

      val replacement = recorder.stageRecordContent(host, "A", NamedScreen("A"))
      if (disposeFirst) {
        recorder.dispose(old)
        recorder.enter(replacement)
      } else {
        recorder.enter(replacement)
        recorder.dispose(old)
      }

      val after = recorder.snapshot()
      assertEquals(before.events.size, after.events.size, "disposeFirst=$disposeFirst")
      assertSame(treeBefore, recorder.current.value)
      assertTrue(after.opening.isEmpty())

      recorder.dispose(replacement)
      assertEquals("stack s1\n  * A (NotComposed)\n", recorder.current.value.shape())
    }
  }

  @Test
  fun aListenerReplacedDuringAnExitKeepsTheOutgoingRecord() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "A [B]")
    val old = recorder.compose(host, "B")
    recorder.report(host, "[A]")

    val replacement = recorder.stageRecordContent(host, "B", NamedScreen("B"))
    recorder.dispose(old)
    recorder.enter(replacement)
    assertEquals(
      "stack s1\n  * A (NotComposed)\n  ~ B (Composed)\n",
      recorder.current.value.shape(),
    )

    recorder.dispose(replacement)
    assertEquals("stack s1\n  * A (NotComposed)\n", recorder.current.value.shape())
  }

  @Test
  fun aReplacementThatFindsItsScreenMakesTheNodeAvailable() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    val old = recorder.stageRecordContent(host, "A", NamedScreen("A"))
    recorder.markUnavailable(old)
    recorder.enter(old)
    assertEquals("stack s1\n  * A (Unavailable)\n", recorder.current.value.shape())

    // Another Circuit that has a presenter and a UI for the screen.
    val new = recorder.stageRecordContent(host, "A", NamedScreen("A"))
    recorder.dispose(old)
    recorder.enter(new)
    assertEquals("stack s1\n  * A (Composed)\n", recorder.current.value.shape())
  }

  @Test
  fun aStackThatIsReportedAgainKeepsItsStagedContent() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "A [B]")
    val old = recorder.compose(host, "B")
    val before = recorder.current.value.dump()

    // The order of one frame in which the Circuit changed.
    val new = recorder.stageRecordContent(host, "B", NamedScreen("B"))
    recorder.dispose(old)
    recorder.stackDisposed(host)
    recorder.enter(new)
    recorder.report(host, "A [B]")
    assertEquals(before, recorder.current.value.dump())
  }

  @Test
  fun aHostIsReleasedWithItsLastUse() {
    val recorder = testRecorder()
    // The first composition of a navigation is abandoned, so its stack is never reported.
    recorder.dispose(recorder.stageRecordContent(Any(), "A", NamedScreen("A")))
    assertEquals(0, recorder.hostCount)

    // Compose does not define whether the stack or its content is disposed first.
    val first = Any()
    recorder.report(first, "[A]")
    val firstContent = recorder.compose(first, "A")
    recorder.stackDisposed(first)
    recorder.dispose(firstContent)
    val second = Any()
    recorder.report(second, "[A]")
    val secondContent = recorder.compose(second, "A")
    recorder.dispose(secondContent)
    recorder.stackDisposed(second)
    assertEquals(0, recorder.hostCount)
    assertEquals("", recorder.current.value.dump())
  }

  @Test
  fun aReplacementThatIsAbandonedDetachesTheNode() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    val old = recorder.compose(host, "A")
    val replacement = recorder.stageRecordContent(host, "A", NamedScreen("A"))
    recorder.dispose(old)
    recorder.dispose(replacement)

    assertEquals("stack s1\n  * A (NotComposed)\n", recorder.current.value.shape())
  }

  // endregion

  // region Diagnostics

  @Test
  fun aStagedScreenIsOpeningAndChangesNoTree() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    val before = recorder.snapshot()
    val calls = mutableListOf<RouteEvent>()
    recorder.addListener { event, _ -> calls += event }

    val token = recorder.stageRecordContent(host, "A", NamedScreen("A"))

    val staged = recorder.snapshot()
    assertEquals(listOf("A"), staged.opening.map { it.name })
    assertEquals(before.events.size, staged.events.size)
    assertTrue(calls.isEmpty())

    recorder.enter(token)
    assertTrue(recorder.snapshot().opening.isEmpty())
  }

  @Test
  fun anAbandonedScreenIsKeptWithItsTime() {
    val time = TestTimeSource()
    val recorder = testRecorder(timeSource = time)
    val host = Any()
    recorder.report(host, "A [B]")
    val before = recorder.snapshot()

    time += 120.milliseconds
    val token = recorder.stageRecordContent(host, "B", NamedScreen("B"))
    time += 30.milliseconds
    recorder.dispose(token)

    val after = recorder.snapshot()
    assertTrue(after.opening.isEmpty())
    assertEquals("B", after.abandoned.single().screen.name)
    assertEquals(150, after.abandoned.single().elapsedMillis)
    assertEquals(before.events.size, after.events.size)
  }

  @Test
  fun onlyTheLastAbandonedScreensAreKept() {
    val recorder = testRecorder()
    repeat(6) { recorder.dispose(recorder.stageContent(NamedScreen("S$it"), parent = null)) }

    assertEquals(
      listOf("S2", "S3", "S4", "S5"),
      recorder.snapshot().abandoned.map { it.screen.name },
    )
  }

  @Test
  fun theScreensThatStartedLastAreKeptInAnyOrderOfDisposal() {
    // Compose does not define the order in which it abandons the content of one composition.
    for (seed in 0 until 50) {
      val recorder = testRecorder()
      val home = recorder.stageContent(NamedScreen("Home"), parent = null)
      val siblings = List(8) { recorder.stageContent(NamedScreen("S$it"), home) }
      val broken = recorder.stageContent(NamedScreen("Broken"), home)

      (siblings + home + broken).shuffled(Random(seed)).forEach(recorder::dispose)

      // Home stays too. Its UI can throw after the content nested in it started.
      assertEquals(
        listOf("Home", "S6", "S7", "Broken"),
        recorder.snapshot().abandoned.map { it.screen.name },
        "seed $seed",
      )
    }
  }

  @Test
  fun theScreensAroundTheLastOneAreKeptAcrossANestedStack() {
    for (seed in 0 until 50) {
      val recorder = testRecorder()
      val home = recorder.stageContent(NamedScreen("Home"), parent = null)
      val siblings = List(8) { recorder.stageContent(NamedScreen("S$it"), home) }
      val account = recorder.stageRecordContent(Any(), "Account", NamedScreen("Account"), home)
      val broken = recorder.stageContent(NamedScreen("Broken"), account)

      (siblings + home + account + broken).shuffled(Random(seed)).forEach(recorder::dispose)

      assertEquals(
        listOf("Home", "S7", "Account", "Broken"),
        recorder.snapshot().abandoned.map { it.screen.name },
        "seed $seed",
      )
    }
  }

  @Test
  fun aDisposalAfterTheStackWasRemovedEmitsNothing() {
    val recorder = testRecorder()
    val host = Any()
    recorder.report(host, "[A]")
    val a = recorder.compose(host, "A")
    val pane = recorder.composeNested("Pane", a)
    recorder.stackDisposed(host)
    val count = recorder.snapshot().events.size

    recorder.dispose(pane)
    recorder.dispose(a)

    assertEquals(count, recorder.snapshot().events.size)
    assertEquals("", recorder.current.value.dump())
  }

  // endregion

  // region Policy

  @Test
  fun aPolicyThatThrowsHidesTheScreen() {
    val recorder =
      testRecorder(
        policy = { screen ->
          if ((screen as NamedScreen).name == "Secret") {
            error("no label")
          }
          ScreenLabel(screen.name)
        }
      )
    val host = Any()
    recorder.report(host, "Home [Secret]")

    assertEquals("Home > (hidden)", recorder.current.value.toPathString())
    val secret = (recorder.current.value.roots.single() as RouteStack).records[1]
    assertSame(ScreenLabel.Hidden, secret.screen)
  }

  @Test
  fun contentWithoutAScreenIsLabeledByClassUnlessThePolicySaysOtherwise() {
    class Sheet(val message: String)

    val byClass = testRecorder()
    byClass.enter(byClass.stageContent(Sheet("secret"), parent = null))
    assertEquals("content Sheet\n", byClass.current.value.shape())
    byClass.enter(byClass.stageContent("Given name", parent = null))
    assertEquals("content Sheet\ncontent Given name\n", byClass.current.value.shape())

    val hidden =
      testRecorder(
        policy =
          object : RouteScreenPolicy {
            override fun label(screen: Screen): ScreenLabel = ScreenLabel("unused")

            override fun contentLabel(content: Any): ScreenLabel = ScreenLabel.Hidden
          }
      )
    hidden.enter(hidden.stageContent(Sheet("secret"), parent = null))
    assertSame(ScreenLabel.Hidden, (hidden.current.value.roots.single() as RouteContent).screen)
    hidden.markContent("show", Sheet("secret"))
    assertEquals("show (hidden)", (hidden.snapshot().events.last() as RouteEvent.Mark).name)
  }

  @Test
  fun thePolicyRunsOnceForEachRecord() {
    val calls = mutableListOf<String>()
    val recorder =
      testRecorder(
        policy = { screen ->
          calls += (screen as NamedScreen).name
          ScreenLabel(screen.name)
        }
      )
    val host = Any()
    val a = recorder.stageRecordContent(host, "A", NamedScreen("A"))
    recorder.report(host, "[A]")
    recorder.enter(a)
    recorder.report(host, "A [B]")
    recorder.compose(host, "B")
    recorder.report(host, "A B [C]")
    recorder.report(host, "A [B] C")

    assertEquals(listOf("A", "B", "C"), calls)
  }

  @Test
  fun attributesAreCopied() {
    val attributes = mutableMapOf("id" to "1")
    val recorder = testRecorder(policy = { ScreenLabel("Pet", attributes) })
    recorder.report(Any(), "[A]")
    attributes["name"] = "leaked later"

    val label = (recorder.current.value.roots.single() as RouteStack).records.single().screen
    assertEquals(mapOf("id" to "1"), label.attributes)
  }

  // endregion

  // region History

  @Test
  fun listenersReceiveEachEventWithTheTreeAfterIt() {
    val recorder = testRecorder()
    val seen = mutableListOf<Pair<Long, String>>()
    val subscription = recorder.addListener { event, tree ->
      seen += event.sequence to tree.toPathString()
    }
    val host = Any()
    recorder.report(host, "[A]")
    recorder.report(host, "A [B]")
    subscription.close()
    recorder.report(host, "A B [C]")

    assertEquals(listOf(0L to "A", 1L to "A > B"), seen)
  }

  @Test
  fun closingARegistrationKeepsTheOthersOfItsListener() {
    val recorder = testRecorder()
    var calls = 0
    val listener = RouteTracer.Listener { _, _ -> calls++ }
    val first = recorder.addListener(listener)
    val second = recorder.addListener(listener)

    first.close()
    first.close()
    recorder.mark("one", emptyMap())
    assertEquals(1, calls)

    second.close()
    recorder.mark("two", emptyMap())
    assertEquals(1, calls)
  }

  @Test
  fun aMarkIsAnEventThatChangesNoNode() {
    val recorder = testRecorder()
    recorder.report(Any(), "[A]")
    val tree = recorder.current.value

    recorder.mark("tab", mapOf("name" to "Inbox"))

    val mark = recorder.snapshot().events.last() as RouteEvent.Mark
    assertEquals("tab", mark.name)
    assertEquals(mapOf("name" to "Inbox"), mark.attributes)
    assertSame(tree, recorder.current.value)
  }

  @Test
  fun contentEventsDoNotPushTransitionsOut() {
    val recorder = testRecorder(maxEvents = 4)
    val host = Any()
    recorder.report(host, "[A]")
    recorder.report(host, "A [B]")
    repeat(20) { recorder.dispose(recorder.composeNested("Row$it", parent = null)) }

    val trace = recorder.snapshot()
    assertEquals(4, trace.events.size)
    assertEquals(38, trace.droppedEvents)
    assertEquals(listOf(Kind.Initial, Kind.Push), trace.transitions.map { it.kind })
    assertEquals("A > B", trace.initial.toPathString())
    assertEquals("A > B", trace.current.toPathString())
  }

  @Test
  fun transitionsAreBounded() {
    val recorder = testRecorder(maxTransitions = 3)
    val host = Any()
    recorder.report(host, "[A]")
    recorder.report(host, "A [B]")
    recorder.report(host, "A B [C]")
    recorder.report(host, "A [B]")
    recorder.report(host, "[A]")

    assertEquals(
      listOf(Kind.Push, Kind.Pop, Kind.Pop),
      recorder.snapshot().transitions.map { it.kind },
    )
  }

  // endregion
}
