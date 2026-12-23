# Tracing

`circuitx-tracing` records the work of each Circuit screen as [Perfetto](https://perfetto.dev/) trace
events. A trace shows how long each presenter and UI takes to create and to compose, and how long a
navigation takes to show its destination.

```kotlin
dependencies {
  implementation("com.slack.circuit:circuitx-tracing:<version>")
}
```

It uses [AndroidX Tracing 2](https://developer.android.com/topic/performance/tracing/in-process-tracing),
which records events in the app process. It is available on Android and desktop JVM.

## Setup

Add tracing to the `Circuit` and wrap the `NavStack`.

```kotlin
val circuit = Circuit.Builder()
  .addPresenterFactory(presenterFactory)
  .addUiFactory(uiFactory)
  .addTracing()
  .build()

@Composable
fun App() {
  val navStack = rememberTracingNavStack(rememberSaveableNavStack(root = HomeScreen))
  val navigator = rememberCircuitNavigator(navStack, onRootPop)
  NavigableCircuitContent(navigator, navStack)
}
```

`addTracing()` calls `Circuit.Builder.addEventListenerFactory()`, so it keeps the event listener
factories that are already set. Call it after `eventListenerFactory()`, because that function
replaces every factory. A trace section includes the callbacks of listeners that you add after
tracing.

Pass the traced `NavStack` to both `rememberCircuitNavigator` and `NavigableCircuitContent`. Every
change of the stack then goes through it. This includes interceptors, system back, and answering
navigators. Navigator wrappers need no changes.

`rememberTracingNavStack()` and `traced()` are experimental. Opt in with `@OptIn(ExperimentalCircuitApi::class)`.

### Install a trace driver

Circuit records nothing until the app installs a trace driver.

On Android, add `androidx.tracing:tracing-wire`. It installs a driver at app startup.

```kotlin
dependencies {
  implementation("androidx.tracing:tracing-wire:<version>")
}
```

This driver records only while a tool runs a tracing session, such as AndroidX Benchmark. Outside a
session, each Circuit event costs one category check.

To record at all times, such as in a debug build, make the `Application` create the driver. It
writes trace files to `noBackupFilesDir/perfetto_traces/`.

```kotlin
class DebugApp : Application(), AbstractTraceDriver.Factory {
  override fun create(): AbstractTraceDriver {
    return TraceDriver(
      context = this,
      sink = TraceSink(context = this),
      isCategoryEnabled = { true },
    )
  }
}
```

On desktop JVM, create the driver at the start of `main`.

```kotlin
val driver = TraceDriver(sink = TraceSink(directory = File("traces")))
@OptIn(DelicateTracingApi::class)
Tracer.setGlobalTracer(driver.tracer)
Runtime.getRuntime().addShutdownHook(Thread { driver.close() })
```

## Events

Sections have a duration and nest on the thread that does the work. Instants mark one point in time.

| Event                              | Type    | Recorded                                                   |
|------------------------------------|---------|------------------------------------------------------------|
| `Circuit.createPresenter <screen>` | Section | Around the presenter factories for the screen              |
| `Circuit.createUi <screen>`        | Section | Around the UI factories for the screen                     |
| `Circuit.present <screen>`         | Section | Around each `Presenter.present()` call                     |
| `Circuit.content <screen>`         | Section | Around each `Ui.Content()` call                            |
| `Circuit.state <screen>: <state>`  | Instant | When the presenter emits a state of a different class      |
| `Circuit.unavailable <screen>`     | Instant | When the screen has no presenter or no UI                  |
| `Circuit.dispose <screen>`         | Instant | When the screen leaves the composition                     |
| `Circuit.push <screen>`            | Section | Around `NavStack.push()`, which `Navigator.goTo()` calls   |
| `Circuit.pop <screen>`             | Section | Around `NavStack.pop()`, named for the screen that it pops |
| `Circuit.forward`                  | Section | Around `NavStack.forward()`                                |
| `Circuit.backward`                 | Section | Around `NavStack.backward()`                               |
| `Circuit.restoreState <screen>`    | Section | Around `NavStack.restoreState()`                           |

The `present` and `content` sections have a `count` argument, which is 1 for the first composition.
A `content` section is also recorded when the UI skips, and is then very short. The navigation
sections have a `from` argument with the screen that was current.

The state instant shows milestones such as a change from `Loading` to `Loaded`. A presenter with one
state class gets one instant, for its first state.

`Navigator.resetRoot()` pops each record and then pushes or restores the new root. The trace shows
that series of sections.

The screen events use the `circuit` category (`CircuitTracing.CATEGORY`). The navigation events use
`circuit.navigation` (`CircuitTracing.NAVIGATION_CATEGORY`). A driver can enable each one separately.

## Navigation flows

A navigation that changes the current record starts a flow. The first `createPresenter`,
`createUi`, `present`, and `content` sections of the new screen join it. Perfetto draws the flow as
arrows from the navigation to those sections. Later recompositions are not part of the flow.

This query gives the time from each navigation to the end of the first `content` section of its
destination.

```sql
SELECT
  nav.name AS navigation,
  MAX(dest.ts + dest.dur - nav.ts) / 1e6 AS ms_to_first_content
FROM slice nav
JOIN following_flow(nav.id) flow
JOIN slice dest ON dest.id = flow.slice_in
WHERE nav.category = 'circuit.navigation'
GROUP BY nav.id
ORDER BY nav.ts
```

A destination that is already composed does not join the flow. This can occur with a `NavDecoration`
that keeps more than one record composed. Content nested inside the destination does not join it
either.

## Presenters that run other presenters

A presenter can run other presenters and combine their states. A child from `Circuit.presenter()` is
recorded inside the `present` section of its parent. For a child that the parent receives as a
dependency, call `traced()`.

```kotlin
class DashboardPresenter(profilePresenter: ProfilePresenter) : Presenter<DashboardState> {
  private val profilePresenter = profilePresenter.traced()

  @Composable
  override fun present(): DashboardState = DashboardState(profile = profilePresenter.present())
}
```

The events use the class name of the presenter. To change it, pass a name, such as
`traced("Profile")`. [`circuitx-route-tracer`](route-tracer.md) records these presenters too.

## Overlays

`circuitx-tracing-overlays` reports each overlay to the tracers of the local `Circuit`. It works with
this artifact and with [`circuitx-route-tracer`](route-tracer.md).

```kotlin
dependencies {
  implementation("com.slack.circuit:circuitx-tracing-overlays:<version>")
}
```

Pass `rememberTracingOverlayHost()` to `ContentWithOverlays`, inside `CircuitCompositionLocals`.

```kotlin
CircuitCompositionLocals(circuit) {
  ContentWithOverlays(overlayHost = rememberTracingOverlayHost()) {
    NavigableCircuitContent(navigator, navStack)
  }
}
```

The events use the class name of the overlay. A `Circuit.show BottomSheetOverlay` section starts when
the app calls `show()` and continues when `show()` returns. A flow links the two parts with the first
composition of the overlay and its screens.

A route tree shows the screens in the overlay as its children.

`circuitx-tracing-overlays` is experimental. Opt in with `@OptIn(ExperimentalCircuitApi::class)`.

## SubCircuits

Each [SubCircuit](subcircuit.md) in the content of a traced `Circuit` is recorded without setup. Its
events use the class name of its `SubScreen`.

## Configuration

Create a `CircuitTracing` to change the screen names, the tracer, or the content that is recorded.

```kotlin
val tracing = CircuitTracing(screenName = { screen -> screen.analyticsName })

val circuit = Circuit.Builder().addTracing(tracing).build()
```

Inside `CircuitCompositionLocals`, `rememberTracingNavStack()` finds this instance. If you call it
outside, pass the instance to it. Navigation flows need the same instance in both places.

The default screen name is the class name without its package, such as `HomeScreen` or `Home.Detail`
for a nested class. Screen fields and state contents are never recorded. Keep custom names short,
stable, and free of user data.

A minified build renames screen classes. Add keep rules for the screen names or set `screenName` to
get readable traces from a release build.

To leave out some overlays, SubCircuits, or traced presenters, set `includeContent`. For example, the
items of a long list create many events as the user scrolls.

```kotlin
val tracing = CircuitTracing(includeContent = { content -> content !is ProfileCardScreen })
```

`CircuitTracing` records to `Tracer.global` by default. Set `tracer` to record to a different driver,
such as `CircuitTracing(tracer = { driver.tracer })` in a test.

## View a trace

Open the trace file in the [Perfetto UI](https://ui.perfetto.dev/). To see it together with a system
trace, open both files with **Open multiple trace files**.

AndroidX Benchmark 1.5 and later merges in-process events into the traces that it captures. Android
Studio system traces do not include them yet. The
[AndroidX Tracing release notes](https://developer.android.com/jetpack/androidx/releases/tracing)
have the current status.
