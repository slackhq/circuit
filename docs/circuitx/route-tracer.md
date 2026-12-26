# Route Tracer

`circuitx-route-tracer` follows where a user is in an app. It records the state of each
`NavigableCircuitContent`, the screens nested in each record, and a bounded history of changes. Use
it to add the route to a crash report, or to build a live view of navigation.

```kotlin
dependencies {
  implementation("com.slack.circuit:circuitx-route-tracer:<version>")
}
```

The API is experimental. Opt in with `@OptIn(ExperimentalCircuitApi::class)`.

## Setup

Create one `RouteTracer` and add it to the `Circuit`.

```kotlin
val tracer = RouteTracer()

val circuit = Circuit.Builder()
  .addPresenterFactory(presenterFactory)
  .addUiFactory(uiFactory)
  .addRouteTracer(tracer)
  .build()
```

Navigation code does not change. The tracer finds nested `NavigableCircuitContent`,
`CircuitContent`, and [SubCircuits](subcircuit.md) without more setup. To add overlays to the tree,
install [`circuitx-tracing-overlays`](tracing.md#overlays).

A presenter that runs inside another presenter is nested in the same screen as content. Presenters
from `Circuit.presenter()` need no setup. For a presenter that is a dependency, call
[`traced()`](tracing.md#presenters-that-run-other-presenters).

`addRouteTracer()` calls `Circuit.Builder.addEventListenerFactory()`. Call it after
`eventListenerFactory()`, because that function replaces every factory.

## Add the route to a crash report

`snapshot()` returns the current tree and the recent history. `export()` converts them with a
`RouteExporter`. `TextRouteExporter` writes plain text with a length limit.

```kotlin
report.attach("route", tracer.snapshot().export(TextRouteExporter()))
```

This is a shortened example from the STAR sample:

```
Current    HomeScreen [PetListScreen > PetDetailScreen(petId=47939718) [PetPhotoCarouselScreen]]
Forward    (none)
Opening    (none)
Abandoned  (none)
Recent     +3.5s PetListScreen -> PetDetailScreen(petId=45966336) (push), ...
History    28 events
```

Brackets hold the content nested in a screen. `Opening` lists screens that started to compose and
are not in the tree yet. `Abandoned` lists screens whose first composition did not complete, for
example because a presenter threw. The screen that threw is the last one in the list or contains it.

If the crash reporter has no error hook, copy the route to it after each change.

```kotlin
val registration = tracer.addListener { _, tree ->
  crashReporter.setKey("route", tree.toPathString())
}
```

The listener runs on the thread that caused the change, so keep it fast. Close `registration` to
remove the listener.

## Control what is recorded

The tracer records a `ScreenLabel` for each screen and does not keep the screen. The default policy
records the simple class name and reads no field. To record a field, copy it into the label.

```kotlin
val tracer = RouteTracer(
  screenPolicy = { screen ->
    when (screen) {
      is PetDetailScreen -> ScreenLabel("PetDetail", mapOf("petId" to "${screen.petId}"))
      is LoginScreen -> ScreenLabel.Hidden
      else -> RouteScreenPolicy.ClassNames.label(screen)
    }
  }
)
```

A minified build renames classes. Keep the names of screen classes, or use a policy with fixed
names.

Overlays, SubCircuits, and traced presenters have no `Screen`. The tracer records their class names,
or the name passed to `traced()`. To change or hide them, implement `RouteScreenPolicy` as an object
and override `contentLabel()`.

To leave some of them out of the tree and the history, set `includeContent`. For example, each item of
a long list adds an event when it appears and another when it leaves.

```kotlin
val tracer = RouteTracer(includeContent = { content -> content !is ProfileCardScreen })
```

`mark(name, attributes)` adds a breadcrumb for state that the tracer cannot see, such as the page of
a pager. The policy does not apply to these marks, so pass only values that are safe to export.

An overlay adds two marks with its label, such as `show BottomSheetOverlay` when the app shows it and
`close BottomSheetOverlay` when `show()` returns.

## Follow the route live

`current` is a `StateFlow<RouteTree>`. It always holds the state of the last applied composition.

```kotlin
val tree by tracer.current.collectAsState()
Text(tree.toPathString())
```

A slow collector can miss trees between two states. To receive every change, use `addListener()`.
Each `RouteEvent` comes with the tree after it. A stack event also carries the `RouteTransition`
that it caused, such as a push, a pop, or a reset.

The tracer follows state. Calls to a `Navigator` in one frame arrive as one change, and calls that
cancel each other produce no event.

## Write an exporter

`RouteExporter<T>` converts a `RouteTrace` to any type.

```kotlin
val pathExporter = RouteExporter { trace -> trace.current.toPathString() }
```

`RouteTrace.treeAfter(n)` returns the tree after the first `n` retained events, so an exporter
can step through the history.

To get the same times in every run of a test, pass a `clock` and a `timeSource`, such as the
`TestTimeSource` from the Kotlin standard library.
