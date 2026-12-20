# Build notes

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
