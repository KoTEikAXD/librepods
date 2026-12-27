# Android development

[Android setup](README.md#installation) · [Interface guidelines](DESIGN.md) · [Rendering checks](UI-RENDERING.md) · [Protocol reference](PROTOCOL.md)

## Development builds

Use JDK 21 to launch Gradle. The checked-in daemon configuration selects
JDK 25. Match [Android CI](../.github/workflows/ci-android.yml) with Android
API 37, Build-Tools 36.0.0 and NDK 30.0.14904198. From the repository root,
run the following commands. On Windows, use `gradlew.bat`.

```sh
cd android
./gradlew :app:verifyPixel
./gradlew :app:collectReleaseArtifacts
```

`verifyPixel` runs app and core unit tests, Android lint, Detekt and both APK
builds. `collectReleaseArtifacts` copies the APKs into `release/` at the
repository root. [version.properties](version.properties) supplies the app
version and version code. See [UI testing](UI-RENDERING.md) and the
[protocol reference](PROTOCOL.md) for implementation details.

## Signing and publishing

Local release APKs are unsigned unless you configure `RELEASE_STORE_FILE`,
`RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`
in untracked `android/local.properties`. Keep your keystore and credentials
out of version control.

The [Android workflow](../.github/workflows/ci-android.yml) publishes signed
previews from `main` using version-specific notes in `android/release-notes/`.
The signed APK comes with `SHA256SUMS`, `aac-eld-source.tar.gz` and
`aac-eld-source.json`. Both build types compile the pinned encoder from
source. See [encoder licensing and notices](tools/native-owned-fdk-tests/README.md#build-and-license-boundary).

GitHub Actions keeps the debug and release downloads for seven days and
the check reports for three days. These limits apply only to workflow
artifacts. Published APKs remain available from [Releases](https://github.com/Ripthulhu/librepods/releases).

Standard builds include the [Ear Tip Fit Test](README.md#ear-tip-fit-test),
its verified sound file and the guided [Hearing Test](README.md#hearing-test).
The tone comparison requires a supported Bluetooth volume reader and
reports uncalibrated digital levels. Only private builds with
`-PpixelHearingBench=true` include the [bench controls](tools/hearing-audio-check/README.md#private-pixel-path)
and save [per-trial logs](tools/hearing-audio-check/relative/README.md#trial-history).

## Focused checks

- `./gradlew :core:detektMain :app:detektMain` runs the production code checks
  defined in `config/detekt/detekt.yml`. Reports go to each module’s
  `build/reports/detekt/`.
- `./gradlew :core:lintDebug :app:lintDebug` writes Android lint reports
  to each module’s `build/reports/lint-results-debug.*`.

Review changes to the Detekt and lint baselines separately from code fixes.
Detailed packet, call and sensor logging is opt-in. Native hook tracing
requires a CMake build with `-DLIBREPODS_NATIVE_TRACE=ON`.
