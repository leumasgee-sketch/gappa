# Changelog

## 1.0.0 (first public release)

The first public version of Gappa, made from the private family app (internal version 2.1.5-mr.120) with all personal data removed.

- Runs with no account and no server: offline models, or Claude with your own API key. Setup asks for a key or lets you skip to offline only.
- Model pack built only from public models (IndicConformer 600M with a public short-word update, Cadence punctuation, Parakeet English, stock IndicTrans2 in both directions), downloaded from this repository's release.
- Generic Claude ruleset with a configurable region (`-Pregion`), and commented sections for your own dialect, names and dictation errors.
- Family names, relay addresses, Firebase project, test-phone tooling, private build and retraining workflows, and village-level places removed.
- New docs: adapting to your people and region, recovering the quality the family data gave, rebuilding the model pack, hosting a relay.
- New tools: `tools/model-pack` (translator export without running model-repository code, pack builder, quick check) and `tools/retrain` (fine-tuning recipe).
