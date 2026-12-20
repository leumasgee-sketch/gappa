# Building Gappa

## Requirements

- JDK 17 or newer
- Android SDK with platform 36, build-tools 35, NDK 28.2.13676358 and CMake 3.22.1 (Android Studio installs them, or use `sdkmanager`)
- About 8 GB of RAM for the native build (one Gradle worker is enough)

Put `sdk.dir=/path/to/android-sdk` in `local.properties`.

## Build

```
./gradlew assembleSideloadRelease -PmodelRepo=OWNER/REPO
```

`-PmodelRepo` is the public GitHub repository whose release holds the model pack (see [model-pack.md](model-pack.md)). For this repository's own releases, that's this repository. Without it the app can't download models by itself, but Settings › Model files can still import the pack zip by hand.

Other build options:

| Option | Default | What it does |
|---|---|---|
| `-PappId=...` | `app.gappa.open` | Application id |
| `-Pregion="..."` | `Maharashtra` | Region named in the Claude prompts ([adapting.md](adapting.md)) |
| `-PclaudeRelayUrl=https://...` | none | Your group relay ([relay/README.md](../relay/README.md)) |
| `-Pcalls` | off | Includes video/voice calls with captions (needs a relay) |

Flavours: `sideload` (an APK you install yourself) and `play` (a Google Play bundle: no self-updater, and Firebase push if `app/google-services.json` is present). Release signing for `play` reads `UPLOAD_KEYSTORE_FILE`, `UPLOAD_STORE_PASSWORD`, `UPLOAD_KEY_ALIAS` and `UPLOAD_KEY_PASSWORD` from the environment. **Never commit a keystore, a password or `google-services.json`.** `.gitignore` already excludes the usual names.

A `sideload` release build without signing environment variables comes out unsigned. Sign it with your own key (`apksigner sign --ks my.jks app-sideload-release-unsigned.apk`), or build `assembleSideloadDebug` for a debug-signed APK.

Only `arm64-v8a` is built. That covers almost every Android phone from the last eight years.

## Tests

```
./gradlew :app:testSideloadDebugUnitTest
```

The unit tests cover the culture rules, the routing between offline and Claude, the chat and call logic, and the prompt builders. They need no phone.

## Continuous integration

`.github/workflows/build.yml` builds the APK and runs the unit tests. It runs only when started by hand (Actions › Build › Run workflow), so it never uses build minutes by surprise.

## Official releases

Pushing a tag such as `v1.0.0` runs `.github/workflows/release.yml`: unit tests, a release APK signed with the project's key (repo secrets `GAPPA_RELEASE_KEYSTORE_B64` and `GAPPA_RELEASE_PASSWORD`), checks on the APK (signing certificate, package id, licence files, no relay address), then a GitHub release with the APK and its SHA-256. Release notes come from `docs/releases/<tag>.md`. Forks don't have these secrets, so the workflow stops at the signing step there; sign with your own key as described above.
