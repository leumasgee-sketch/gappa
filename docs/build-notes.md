# Build notes

## 1.0.2 (versionCode 3), 2026-12-24, updated 12-27

**What changed:** ported from private 2.1.5-mr.123 to mr.139 (app code 2832295..2b9c645, comments scrubbed). See CHANGELOG.md.

- `tools/Unsure` (+ `UnsureTest`, `WordSureTest`): per-word confidence from `IndicConformerRecognizer`; words under 50 % are underlined. Measured on 300 public clips: 4.5 % of words marked, 64 % of those really wrong (12 % / 72 % with room echo).
- `culture/PhraseFix` (+ `PhraseFixTest`, `test/resources/phrase_fix.tsv`) and `assets/culture/phrases_mr.bin` (1.8 MB, IndicVoices transcripts and AI-written lessons only), called from `AsrFixes.apply`, only when My language isn't Marathi.
- Memory on phones under 5.2 GB: `Translator.ensureLoaded(direction)`, `WalkieTalkieService` Claude-first, `Recognizer.closeOther`.
- `ModelStore.importPatch` / `finishPatches` and `PackUpdates` patch field (`ModelPatchTest`): small decoder-only model updates through a relay's pack manifest. Not used without a relay.
- `Chat.screenPoll`, `LiveLink.carriesAll/covers` (`ScreenPollTest`): fewer relay requests from phones without push.
- From mr.126-128 (10741794..839ac22): `tools/RestartActivity` (own `:restart` process; language change restarts the app, `MyLanguage.setNow`), `Listen` / `SpeakButton` / `TTS` (repeat-tap guard, warm-up, no-voice notice, `ListenTest`), `VoiceShare` message-mic clips (`from` field, no Claude text, `VoiceShareTest`), calls (`CallActivity.toShow`, `CallPolicy.otherWins` re-hearing, `CallLogicTest`), `LiveLink.RECHECK` (4001) and `relay/chat.js liveTo` (deliver the ring, then close an hour-old link).
- From mr.129-139 (839ac22..2b9c645): `chat/Drafts`, `chat/Ago` (+ `AgoTest`), `ChatActivity.sendAfterLeaving`; calls: `CallWords` (running transcript), `CallSplit` (+ test), `CallNet` (low service mode, + test), `CallReader` / `CallVoice` (read aloud, + `CallReaderTest`), `CallSent` (+ test), `CallMemory` (2 GB phones); `chat/SetupHelp` / `SetupHelpActivity` (+ `SetupHelpTest`) with `relay/help.js` and the relay admin page; `tools/UpdateRule` (+ test), `PlayUpdate` (play: in-app update API, `com.google.android.play:app-update`; sideload: no-op); `PackUpdates` one job at a time; `LogSender` sends voice clips on Wi-Fi. Public-only: `NoRelay` also hides `reportProblem` and `setupHelp`; `relay/PRIVACY-TEMPLATE.md` (+ regenerated `privacy.js`) gained a Setup help paragraph.
- Not ported from mr.129-139: the private test-partner audio clips and `TestMic` (gappaTest flavour), test-build workflow files, private plan docs, relay test tools.
- Not ported: private monitoring workflows and tools, Play upload files, the private echo-model pack files, the Play bundle language-split setting (Play only), the private relay's test-device viewer list.

**How to build:** as 1.0.0. Release: push tag `v1.0.2`. Model pack unchanged (packs-public-v1).

**Tested:** 225 unit tests pass; release Java compile passes. Not checked on a device.

## 1.0.1 (versionCode 2), 2026-12-21

**What changed:** fixes from the 1.0.0 test on a 3 GB Fire tablet (GitHub pack download 4.5 min + 3 min unpack; both translation directions offline: passed). See CHANGELOG.md.

- `family/NoRelay.java` (+ `NoRelayTest`): rules for phones without a group relay: which Settings rows hide (`claudeAccessRequest` always; `shareLogs`, `shareTraining`, `shareChatTraining`, `shareVoice` only while off) and that the battery step can be skipped right away.
- `SetupActivity`: battery step optional with "Skip for now" (no relay); no-relay wording on the battery step, the tests step and the last screen (Chats line only when the Chats tab exists, `NavBar.chats`).
- `SettingsFragment`: `applyAdvanced` also applies `NoRelay`; without a relay the key, relay-address and logs rows are relabelled ("Claude API key", "Group relay address (optional)", "Share logs").
- Strings (en + mr): WhatsApp access notice, Claude mode description and "Run setup again" no longer assume a family relay.

- Ported from private 2.1.5-mr.121 (comments scrubbed; Play-only files and the call-replay timing data not ported): `CallActivity` (landscape captions, picture-in-picture on leaving a live call), `CallRing` (screen lit while ringing), `LiveLink` (per-chat retry backoff, `LiveLinkBackoffTest`), `SettingsFragment.callSettings` (Settings › Calls, only with `-Pcalls`), `Ui` (clearer switch), `Panel`, `relay/chat.js` (hourly access re-check, kick removed members, cancel ring when the caller hangs up on the call line), app name in `Downloader` / `CrashRecorder`.
- Ported from private 2.1.5-mr.122 (2fce3de..2832295, scrubbed): `Router` / `WalkieTalkieService` (Claude-only display), `Translator.loadModels` (lazy load; the public no-NLLB rule kept), `ClaudeTranslator.NOTES_OUTPUT` + `CultureViews` / `FaceToFace` (Claude notes), `SettingsFragment` (Advanced lock-down; `NoRelay` kept), `BatteryCheck.steps` (+ `BatteryStepsTest`), `Recognizer.switchTo`, calls (`CallActivity`, `CallSession`, `CallCutter`, `CallPolicy.collapseLoops` + `CallLoopTest`). Not ported: the private one-time `SettingsReset` (a family-phone migration), the relay's Shika download route, Play-only files, the call-replay timing data.

**How to build:** as 1.0.0. Release: push tag `v1.0.1` (release.yml). Model pack unchanged (packs-public-v1).

**Tested:** 157 unit tests pass; release Java compile passes. Not yet checked on a device (needs an APK build).

## 1.0.0 (versionCode 1), 2026-12-20

**What changed:** first public build. See [CHANGELOG.md](../CHANGELOG.md). It came from the private app at 2.1.5-mr.120 with:

- `family/Group.java`: `hasRelay()`. Without a relay, setup skips the log, training, chat-training and voice questions, and the Claude step offers only an own key or "offline only" (`SetupActivity.claudeOwnKey`, `AccessRequest.showDialog`).
- `family/PublicPack.java` + `ModelDownload`: downloads `packs-public-v1` straight from `github.com/<modelRepo>/releases/download/...` when `-PmodelRepo` is set. The relay path stays for relay builds.
- `cloud/ClaudeTranslator`: `REGION` (BuildConfig), bundled `assets/claude/ruleset.md` for own-key phones, and region in the caption prompts.
- `app/build.gradle`: `-PappId`, `-PmodelRepo`, `-Pregion`, `-PclaudeRelayUrl` (default empty), `-Pcalls`. Gappa Test, the test relay and Firebase ids removed. The test partner is always the empty stand-in.
- Private names in code comments and tests replaced with made-up ones. User-facing text that named the original admin became "the admin" / "ॲडमिन".
- Review round 2 (licences and robustness): RTranslator's NLLB tokenizer (`sentencepiece_bpe.model`, CC BY-NC 4.0) and the NLLB fallback removed (`Translator` now reports a missing IndicTrans2 folder instead); licence files copied into the APK at `assets/licenses/` by the `copyLicenseAssets` Gradle task; `punct_mr/NOTICE` with the exact Gemma notice and the full MIT text for Cadence-Fast in the pack (pack rebuilt); `CLAUDE_RELAY_URL` is read only from `-PclaudeRelayUrl`, never from the environment; the model download stays on a slow but moving single source, never writes past the pack size and backs off on empty connections (`StallWatchTest`); relay JSON bodies checked for size and shape before use; README, CONTRIBUTING and issue templates say the project is an as-is snapshot.

**How to build:** [building.md](building.md). The model pack: [model-pack.md](model-pack.md) (`Gappa-public-v1-model-pack.zip`, 1,648,475,261 bytes, sha256 `f45fce88a73df8f4a29ea5a26fda4f5ab79ee182bae5c916cd82baefd0848f6c`).

**Known issues:**

- A few legacy upstream strings (old cloud-cost and key-file tutorial text) are still in `strings.xml` but not reachable in the normal flow.
- Settings still shows the relay and log-upload options when there is no relay. They do nothing until a relay address is set.
- The speech and punctuation ONNX conversions can't yet be reproduced from scripts in this repository ([model-pack.md](model-pack.md)).
- English → Marathi from the stock model is more formal ("textbook") than people write in chat. Claude, or your own fine-tune, fixes that ([recovering-quality.md](recovering-quality.md)).
