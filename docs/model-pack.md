# The model pack

The offline models are too big for the APK, so the app downloads them once (Wi-Fi, about 1.6 GB) from the public release named in `PublicPack.java` (`TAG` and `ASSET`), on the repository given at build time with `-PmodelRepo=owner/repo`. The download resumes after a dropped connection and checks the zip's SHA-256. Each folder is then checked against its own `SHA256SUMS.txt` before the app uses it. The same zip can also be imported by hand: Settings › Show advanced settings › Model files.

## Contents of `Gappa-public-v1-model-pack.zip`

| Folder | What | Source | Licence |
|---|---|---|---|
| `indic_mr600/` | Marathi speech recognition | [ai4bharat/indic-conformer-600m-multilingual](https://huggingface.co/ai4bharat/indic-conformer-600m-multilingual): 1×1 convolutions rewritten as matrix products, encoder int8, Marathi RNNT head split into three small files. The three small files were further fine-tuned on public [IndicVoices](https://huggingface.co/datasets/ai4bharat/IndicVoices) Marathi clips for short words | MIT (model), CC BY 4.0 (IndicVoices) |
| `punct_mr/` | Marathi punctuation | [ai4bharat/Cadence-Fast](https://huggingface.co/ai4bharat/Cadence-Fast): vocabulary cut to 66,116 pieces, ONNX int8. Tokenizer: Gemma 3 | MIT (Cadence-Fast); as a Gemma 3 derivative, also the [Gemma Terms of Use](https://ai.google.dev/gemma/terms) and Prohibited Use Policy (copies in the folder) |
| `parakeet_en/` | English speech recognition | [nvidia/parakeet-tdt-0.6b-v2](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v2), int8 ONNX ([sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) export) | CC BY 4.0 |
| `indictrans2/` | Marathi → English translation | [ai4bharat/indictrans2-indic-en-dist-200M](https://huggingface.co/ai4bharat/indictrans2-indic-en-dist-200M), weights unchanged, int8 | MIT |
| `indictrans2_en_mr/` | English → Marathi translation | [ai4bharat/indictrans2-en-indic-dist-200M](https://huggingface.co/ai4bharat/indictrans2-en-indic-dist-200M), weights unchanged, int8 | MIT |

Every folder carries its licence file. No file in the pack was trained on, or contains, private conversations.

## Rebuilding the translators

The translator folders can be rebuilt from scratch (tested with the versions in `tools/requirements.txt`, Python 3.13, about 4 GB RAM, no GPU):

```
python3 -m venv venv && . venv/bin/activate
pip install --index-url https://download.pytorch.org/whl/cpu torch==2.16.0
pip install -r tools/requirements.txt huggingface_hub
hf auth login      # then accept the terms on each model page (AI4Bharat approves automatically)
hf download ai4bharat/indictrans2-indic-en-dist-200M --local-dir it2-indic-en
hf download ai4bharat/indictrans2-en-indic-dist-200M --local-dir it2-en-indic

python tools/model-pack/export_indictrans2.py it2-indic-en stage/indictrans2
python tools/model-pack/export_indictrans2.py it2-en-indic stage/indictrans2_en_mr
cp it2-indic-en/model.SRC stage/indictrans2/it2_model.SRC
cp it2-en-indic/model.SRC stage/indictrans2_en_mr/it2_model.SRC
python tools/retrain/make_vocab.py it2-indic-en stage/indictrans2
python tools/retrain/make_vocab.py it2-en-indic stage/indictrans2_en_mr
python tools/model-pack/check_translators.py stage/indictrans2 mr-en
python tools/model-pack/check_translators.py stage/indictrans2_en_mr en-mr
```

`export_indictrans2.py` rebuilds the network in plain PyTorch from the checkpoint's weights, so no code from the model repository is run. The published pack was made from weights whose SHA-256 matches the official `pytorch_model.bin` files:

- indic-en: `3a1ffde8f165ef552456958dcb162905f6b380c7873e5c05226106a5c26145f1`
- en-indic: `52671a26e4e5f06a86b2f890dea7163db28c01fc1449a3da80d7cc990c41fef0`

## The speech and punctuation folders

`indic_mr600/`, `punct_mr/` and `parakeet_en/` are ONNX conversions made during private development (sources and changes above, and in each folder's licence file). The scripts that converted them were one-off and were not kept in a reusable form, so they are not included here. To replace them, start from the sources listed above. The file names and the inputs and outputs the app expects are described at the top of `IndicConformerRecognizer.java`, `PunctuationRestorer.java` and `ParakeetRecognizer.java`.

## Making and publishing a new pack

1. Put the five folders in one staging folder, each with its `LICENSE*` file. The licence and version notes used in `packs-public-v1` are in `tools/model-pack/pack-text/`.
2. `python tools/model-pack/build_pack.py stage Gappa-public-v2-model-pack.zip`. This writes each `SHA256SUMS.txt`, zips everything, and prints `ASSET`, `SIZE` and `SHA256`.
3. Make a public GitHub release with a new tag, for example `packs-public-v2` (the relay only serves tags starting with `packs-`), and attach the zip.
4. Put the tag and the printed values in `app/src/main/java/nie/translator/rtranslator/family/PublicPack.java` and build. Phones that already have models keep them. Settings › Model files can import a new pack by hand.

A relay can also offer newer packs to its phones without a new app build (`/v1/pack/manifest`, see [relay/README.md](../relay/README.md)).
