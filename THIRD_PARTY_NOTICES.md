# Third-party notices

Gappa's own code is under the Apache License 2.0 (LICENSE.txt), based on RTranslator by Luca Martino (NOTICE.txt). Files changed from RTranslator carry the date and a short note of what changed in their header comments or in CHANGELOG.md / docs/build-notes.md. This file lists third-party material **bundled in the app**. The downloadable model pack has its own licence files in each folder (see docs/model-pack.md).

## Fonts (app/src/main/res/font), from RTranslator

| Files | Font | Licence |
|---|---|---|
| `nunito*.ttf` | Nunito, Copyright 2014 The Nunito Project Authors (github.com/googlefonts/nunito) | SIL Open Font License 1.1, full text in [licenses/OFL-1.1.txt](licenses/OFL-1.1.txt) |
| `nunito_sans*.ttf` | Nunito Sans (github.com/googlefonts/NunitoSans) | SIL Open Font License 1.1 |
| `noto_sans.ttf` | Noto Sans (github.com/notofonts) | SIL Open Font License 1.1 |
| `roboto_medium.ttf` | Roboto (Google) | Apache License 2.0 (LICENSE.txt) |

## Bundled model files (app/src/main/assets)

| Files | What | Source and licence |
|---|---|---|
| `indic_mr_rnnt/` | Small fallback Marathi speech decoder, used before the model pack is installed | See `indic_mr_rnnt/LICENSE_IndicConformer.txt` (AI4Bharat IndicConformer, MIT; `model.int8.opt.rnnt.onnx` from nmukthap/vertexvoice-indic, Apache 2.0) |
| `culture/common_mr.txt` | Everyday Marathi word list | Built from public transcripts of AI4Bharat IndicVoices (CC BY 4.0) and Google FLEURS (CC BY 4.0), and the IndicTrans2 vocabulary (MIT) |
| `culture/common_en.txt`, `culture/loanwords.tsv`, `culture/dictionary.tsv` | Word lists and the culture dictionary | Written for this project; Apache 2.0 like the code |

## Native code (app/src/main/cpp/third_party)

`app/src/main/cpp` is Google SentencePiece (Apache 2.0, `LICENSE` there). Its `third_party` folder holds abseil-cpp, protobuf-lite, darts-clone and esaxx, each with its own licence file.

Gappa does not ship RTranslator's NLLB tokenizer (`sentencepiece_bpe.model`, CC BY-NC 4.0) or any NLLB model; the NLLB fallback was removed.

A copy of this file, the OFL text and the native-code licences is inside the APK under `assets/licenses/`.

## Not bundled, used over the network only if you choose

Anthropic's Claude API (your own key, or a relay you run), and GitHub (the model pack download).
