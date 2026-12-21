# Changelog

## 1.0.1

Fixes from the first real-device test of 1.0.0, plus the family app's call improvements. Same model pack.

- Setup no longer traps you on the battery step: without a group relay it's marked optional and has "Skip for now" from the start. With a relay it works as before.
- Leftover family-version wording removed when there's no relay: the battery step, the test step ("the admin sees..."), the last setup screen ("message your family"), the WhatsApp access notice, and Settings ("Claude API key or family code", "Family relay address", "Send logs now").
- Settings hides rows that only work through a relay (Claude access request, sharing switches that are off). A sharing switch that is on always stays visible so it can be turned off.
- From the family app's next version (internal 2.1.5-mr.121), for relay builds with calls: captions read better on tablets held sideways; leaving a live call shrinks it to a picture-in-picture window (so low-memory phones don't kill it); the screen stays lit while a call rings; the call settings also live in Settings › Calls; a clearer on/off switch; chat connections back off politely after failures; and the relay re-checks access hourly and drops people removed from a group at once.
- Crash files and download titles use the app's own name.
- From internal 2.1.5-mr.122: with Claude on, only Claude's translation is shown (the offline line appears only if Claude fails or is slow), and the offline translators load only when first needed, which saves memory; Claude's short notes are back on the Translate screen; "Check before sending" is off by default; riskier settings sit behind Advanced; realme/OPPO battery steps in the phone's own words; a low-memory speech switch fix; large-text labels shrink instead of breaking words. Calls (relay builds): an Open mic / Hold to talk switch on the call screen, read-aloud removed, your own voice no longer leaks back as their caption on the loudspeaker, room-noise word loops are dropped, and fewer sentences are cut in half.

## 1.0.0 (first public release)

The first public version of Gappa, made from the private family app (internal version 2.1.5-mr.120) with all personal data removed.

- Runs with no account and no server: offline models, or Claude with your own API key. Setup asks for a key or lets you skip to offline only.
- Model pack built only from public models (IndicConformer 600M with a public short-word update, Cadence punctuation, Parakeet English, stock IndicTrans2 in both directions), downloaded from this repository's release.
- Generic Claude ruleset with a configurable region (`-Pregion`), and commented sections for your own dialect, names and dictation errors.
- Family names, relay addresses, Firebase project, test-phone tooling, private build and retraining workflows, and village-level places removed.
- New docs: adapting to your people and region, recovering the quality the family data gave, rebuilding the model pack, hosting a relay.
- New tools: `tools/model-pack` (translator export without running model-repository code, pack builder, quick check) and `tools/retrain` (fine-tuning recipe).
