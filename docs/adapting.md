# Adapting Gappa to your people and region

Gappa works out of the box for everyday Marathi ⇄ English. It gets noticeably better when it knows *your* people, places and way of speaking. Everything below is optional. The steps go from easiest (no tools needed) to hardest (retraining a model).

> **Keep private things private.** Most of these files hold names, places and phrases from real conversations. Keep them on your phone or in a private repository. If you publish a build, publish only the generic parts.

## 1. On the phone, no tools needed

| What | Where | Effect |
|---|---|---|
| Your name and gender | Setup (name), Settings › "I am a woman" | Claude uses the right Marathi verb endings for you (गेलो / गेले) |
| Politeness | Settings › "How to address the listener in Marathi" | तुम्ही (respectful) or तू (close family, friends) in outgoing Marathi |
| Kinship words | When English has uncle, aunt or cousin | Gappa asks which side of the family, so Marathi gets the exact word (मामा, काका, आत्या, मावशी…) |
| Translation rules (Claude) | Settings › Claude mode › Translation rules | Free-text rules sent to Claude with every message, e.g. "Call my mother Aai, never Mother" |
| Corrections | Long-press a translated line › Correct this | Saved on the phone; with a relay they can feed retraining (section 6) |
| Learned loanwords | Automatic | English words your contacts say in English (फोन, टेन्शन) are kept as English in outgoing Marathi |

## 2. Your region in the Claude prompts

The prompts mention a region so Claude uses the right local Marathi. The default is "Maharashtra".

- **Build-time:** `./gradlew assembleSideloadRelease -Pregion="Kolhapur district, Maharashtra"`.
- **Ruleset:** `app/src/main/assets/claude/ruleset.md` is the full instruction Claude gets (for phones using their own key). It has commented-out sections at the end for:
  - **Local dialect:** words and grammar of your area, for example a progressive form, local slang, or how people spell common words in chat.
  - **Dictation errors:** names and words your phone's voice typing keeps getting wrong, written as `Name ← what it hears`.
  - **People and places:** who you write to, so names are recognised. Recognition only: Claude is told never to add them to translations.
- **With a relay:** the relay serves the ruleset from its admin page (`/admin`). You can edit it there without rebuilding, and every phone on the relay uses the new version.

Write the ruleset the way you'd brief a human interpreter: short, concrete, with examples ("X → Y, not Z"). The private family version's ruleset was about 70 lines.

## 3. Names and places: `family.tsv`

The culture layer reads `culture/family.tsv` if it exists. Names in it:

- are protected from being translated as words. For example, कमल is also the word "lotus", and the app keeps it as the name;
- get the right case endings put back (आशेसाठी → आशासाठी);
- are repaired when speech recognition splits or garbles them, and fixed when the translator respells them;
- keep their spelling in both scripts, so it doesn't drift.

Format: the same tab-separated columns as `app/src/main/assets/culture/dictionary.tsv` (category, Marathi forms, English forms, note in English, note in Marathi, plain rewrite, plain language, misheard forms, flags). Use category `family` for people and `place` for places. Separate the forms with `|`. Example (fictional):

```
family	रवी|रवीभाऊ	Ravi	cousin on the father's side; lives in Pune
family	आशा	Asha	Ravi's sister
place	शिवाजीनगर	Shivajinagar	our village
```

How to put it on the phone, without building anything:

- **Model files import:** zip a folder `culture/` containing `family.tsv` and a `SHA256SUMS-family.txt` (`sha256sum family.tsv > SHA256SUMS-family.txt`), then open Settings › Show advanced settings › Model files and import the zip.
- **Drop-in:** copy any `.tsv` with the same columns to `Android/data/<app id>/files/culture/` over USB. It's read on the next start.

## 4. The culture dictionary (regional detail)

`app/src/main/assets/culture/dictionary.tsv` covers Maharashtra's districts, big towns, pilgrimage sites, festivals, food, customs, kinship terms, offices and idioms. The private version also listed talukas and villages around one family's home. Those were removed. Add the places and words of your own area in the same format, either in that file (for a build) or as a drop-in `.tsv` (section 3).

## 5. Fixing repeated mishearings

`files/culture/asr-fixes.txt` on the phone holds `lang<TAB>heard<TAB>fixed[<TAB>kind]` lines. Example (made up): `mr	कमळ ताई	कमला ताई`, for a recogniser that keeps hearing the name Kamala as कमळ ("lotus"). They're applied to what the recogniser heard, before translating, even offline. A relay can serve this list to every phone (`/v1/asr-fixes`). Without one, copy your file over USB to `Android/data/<app id>/files/culture/asr-fixes.txt` (the same folder as the drop-in `.tsv` files in section 3); it is read the next time the app starts. Lines must be separated by real tab characters, not spaces. Files over 256 KB are ignored. Section 6 shows how to find these automatically.

## 6. Learning from your own conversations (needs a relay)

With a group relay (see [relay/README.md](../relay/README.md)), each person can choose, separately, to send:

- **diagnostics** (no message text),
- **translation pairs**: the phone's translation next to Claude's, for retraining,
- **their own voice clips**, for speech-recognition retraining.

All three are off by default, and every relative is asked on their own phone. The data lands in a private GitHub repository you name (`LOGS_REPO`). From there:

1. **Mishearing list:** compare what the recogniser heard with Claude's cleaned version, keep word groups that are wrong again and again, check on held-out lines that fixing them helps, and publish `asr-fixes.txt`.
2. **Ruleset updates:** read where Claude and the offline translator disagree and turn repeated patterns into ruleset lines.
3. **Retraining the offline translators** on the collected pairs: see [recovering-quality.md](recovering-quality.md).

## 7. Another language pair

The app is built around Marathi, but most of the design carries over to other Indic languages that IndicTrans2 and IndicConformer cover (22 scheduled Indian languages). You would need to change the language tags (`mar_Deva`), the speech model's vocabulary and RNNT head, the culture dictionary, the Marathi interface strings (`values-mr`), and the ruleset, plus the recogniser's output handling, punctuation, number and date formats, and the tests. The translator export script (`tools/model-pack`) works for any IndicTrans2 language pair; the speech and punctuation conversions have no script here (see [model-pack.md](model-pack.md)), so a port of those is a research project, not a recipe.
