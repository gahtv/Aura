# Migrating a focus family

Work on one surface family at a time. Start with the existing focus inventory and its emulator replay rows. List each leaf, entry, six D-pad actions, opener/return targets, and loading/empty/error variants before editing. Preserve activation and navigation semantics where the contract doesn't call for a change.

See [Focus system](ARCHITECTURE.md#focus-system) for ownership and handoff
invariants shared across families.

## Runtime pattern

1. Read `LocalFocusRuntime` and `LocalFocusScope`. AppRoot supplies a distinct `CoordinatedFocusScope(entry, ScopeKind.Destination, active)` for each destination instance. For an overlay, use the shared `OverlayFocusScope` and `rememberOverlayFocus` bindings; nest scopes only when variants truly have independent ownership.
2. Give each actual focusable leaf a `FocusId(scope, RegionId("family_region"), TargetKey(stableKey))`. Use data IDs and a stable occurrence key for duplicates, not displayed text or a lazy index. Attach `Modifier.coordinatedFocusTarget(runtime, id, ownsMovement = true) { key -> ... }` **before** the focusable modifier. Eligibility is based on placement and observer notifications; make disabled/hidden leaves genuinely ineligible, not merely invisible.
3. Resolve arrows to `Edge.Move(id)`, local `Edge.Stay` at boundaries, or `Edge.OpenRail` at authored destination LEFT boundaries. Use `Edge.DelegateToSystem` for controls intentionally keeping their own keyboard behavior (e.g. IME). `Edge.Unmapped` leaves the event to the normal path, rather than expressing a boundary. To run an authored arrow action with `Edge.Run`, register a matching `runAction` on the target. Keep OK and BACK on the Compose activation and BackHandler paths unless the surface explicitly intercepts them.
4. Use `runtime.enter(id)` for initial focus once the appropriate visible state is composed. For lazy targets, add one `FocusMaterializer(runtime, scope, region)` which looks up the key in the current data and reveals the lazy item. The runtime owns cancellation, deadlines and observer-confirmed acceptance; do not add a second frame retry loop.
5. Capture the actual eligible opener (stable ID) before opening a modal. Have the owner call `runtime.restoreFromModal(origin)` after the modal has left composition, not before. If an action can remove the opener, design a content fallback; never route fallback to the rail. Preserve compatibility for test previews and unmigrated consumers, but do not introduce new direct legacy helper calls in migrated screens.

Examples: `SettingsFocus.kt` for a directional graph, `SettingsScreen.kt` for materialization and opener IDs, and `BioDialog.kt` for nested ownership and restoration. `FocusContract` also has state-specific entry/restore hooks in the model; the current Compose runtime adapter supplies per-leaf resolution, not arbitrary contract injection.

## Tests and emulator replay

- Follow `app/src/test/java/com/hans/aura/ui/settings/SettingsFocusTest.kt`: establish a real composed destination, enable the window on idle, send paired key-down/up events through `runtime.dispatch`, and assert the focused semantics node. Check key-up ownership, exact return, and no unintended rail focus. `BioFocusReturnTest.kt` exercises modal entry and BACK. Include empty/error/disabled and lazy boundary tests as applicable.
- Run the family's existing and added suites together: `./gradlew :app:testDebugUnitTest --tests '*SettingsFocusTest' --tests '*NavigationRailTest'`. Do not run Gradle tests concurrently in the **same checkout**: they can replace each other's test-results files.
- Set up the disposable server and TV using [scripts/focus](../scripts/focus/README.md). Build with `./gradlew :app:assembleDebug`, then install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Use `focus-tv.py dump` to identify the current leaf, `focus-tv.py trace CASE left right` to press keys and save `AuraFocus` logcat lines, and `focus-tv.py shot rewrite/CASE` to capture the final screen. Document the reproducer, expected/actual leaf and screenshot path. An accepted handoff plus a focused semantics/screenshot target is stronger evidence than a focus request alone.
- One worker should own the emulator at a time. Prefer automated coverage of the focus matrix and a short TV smoke check for the changed paths. Run the full unit suite and lint for integration; inspect the release DEX for debug markers when changing trace wiring.

## Parallel ownership

Prefer changes inside your family's UI and tests. Coordinate before touching `FocusCoordinator.kt`, `FocusRuntime.kt`, `AppRoot.kt`, `MainActivity.kt`, `FocusSupport.kt`, `Components.kt`, `NavActions.kt` or the rail. Common menu/picker work also intersects card/row invokers; coordinate their API edits with the destination workers. Keep legacy helper implementations for the follow-up removal PR; finding zero production callers outside the adapter is a migration exit check, not permission to delete the adapter on this branch.
