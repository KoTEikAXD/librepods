# UI navigation and rendering

[Build and test](DEVELOPMENT.md) · [Settings interactions](DESIGN.md) · [Device session rules](PROTOCOL.md#automatic-settings-and-live-edits)

## Navigation

Use Navigation3 single-pane scenes. `SwipeBackNavDisplay` sends the
left-edge drag and system Back to one dispatcher. Header buttons act only
on the current destination. A disconnect can update the stack directly.
Each destination paints its own surface, saves list position and releases
its preview when disposed. If the device map is still loading after a
rebind, keep the restored destination with a working Back action.

The [Pixel226 notes](release-notes/2.0.0-alpha.1-pixel226.md) cover the
blank-page and stuck Back regressions. Independently animated scenes could
compete for one entry. Verify the page content as well as its background.
See Android’s [scene ownership](https://developer.android.com/guide/navigation/navigation-3/scenes)
and [destination animation](https://developer.android.com/guide/navigation/navigation-3/animate-destinations)
guides.

## Scrolling and drawing

- Emit [individual lazy rows](https://developer.android.com/develop/ui/compose/lists#tips-on-using-lazy-layouts)
  through `StyledListSection`. Give each control a unique section key and a
  content type. Collect the section and its conditional rows together so
  inserting a row preserves its neighbors’ state and group shapes.
- Keep ordinary headers opaque. Reserve backdrop effects for overlays and
  active controls. Resolve the requested icon only. Read selection alpha
  in `graphicsLayer` and pressed colors during drawing, using the cached
  outline until the shape or size changes. See [deferred state reads](https://developer.android.com/develop/ui/compose/performance/bestpractices#defer-reads)
  and [graphics modifiers](https://developer.android.com/develop/ui/compose/graphics/draw/modifiers).
- Collect connection and control session separately in `NativeSpatialAudioRow`.
  Reuse the controller’s root connection. A temporary client for permission
  recovery closes when the row leaves composition or support becomes known.
  Support alone cannot authorize an edit. Check the current owner, availability
  and busy state.

## Verification

Run `./gradlew :app:verifyPixel` from `android/`. Inspect the Apple and
Material previews in `app/build/overlay-previews/`.

| Check | Expected behavior |
| --- | --- |
| Forward, header Back, system Back and cancelled gestures | Each frame retains page content. Repeated taps and stale callbacks cannot pop a replacement destination. Advance the test clock one frame at a time and drain layout work. |
| Disconnect and return | Back stays usable, previews release and list position survives navigation. |
| Conditional rows and large text | Row state stays with the same control. Only nearby rows compose. The last row remains reachable. |
| Scrolling, pressing and selection | The fixed header interior stays unchanged. Check antialiased edges separately. Intermediate color and alpha frames avoid recomposing rows. |
| Spatial audio row | Recreating a supported row reuses its client. Unrelated reports leave overview subscriptions alone. A session change updates ownership. |

These checks cover the [Pixel227 rendering changes](release-notes/2.0.0-alpha.1-pixel227.md).
They cannot measure physical frame time, dropped frames or sustained scrolling.

### Physical-device follow-up

Android's built-in
[System Tracing](https://developer.android.com/topic/performance/tracing/on-device)
can record a Perfetto trace on the phone without an ADB connection.

1. In Android **Developer options → System Tracing**, enable its Quick Settings
   tile.
2. Open the signed release with the AirPods connected, start **Record trace**,
   and scroll the connected-settings page down and back up. Open and leave a few
   menus using both the header arrow and Android Back.
3. Stop recording from the tile or notification and inspect the saved trace. Keep
   the reproduction short and record the app version, theme and refresh-rate
   preference so a later build can repeat the same journey.

In [Perfetto's FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline),
compare the app's expected and actual frame intervals, then inspect the matching
main-thread, RenderThread and SurfaceFlinger work. A missed deadline establishes
jank but does not by itself identify recomposition as the cause. The actual
timeline includes GPU completion. Check SurfaceFlinger delays separately.
Use each frame’s own deadline on a variable-refresh display. Named composable sections require the
appropriate [composition-tracing setup](https://developer.android.com/develop/ui/compose/tooling/tracing)
and are not promised by an ordinary release trace.
