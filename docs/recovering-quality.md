# Recovering quality after removing personal data

The private family version of Gappa learned from one family's real conversations. To publish it, everything that came from those conversations was removed. This page lists each part that was removed, how much it helped, and how to rebuild it for your own family or region.

The numbers come from the private version's own held-out tests. Those test sets were family messages, so they are not published. Treat the numbers as a guide to how much each step is worth, not as benchmarks.

## What is the same as the private version

These were built only from public models and data, so the public build ships them unchanged:

| Part | Source | Gain it brought (private tests) |
|---|---|---|
| Marathi speech recognition | AI4Bharat IndicConformer 600M, int8 | Word error rate 17.9% → 15.3% on 400 public clips; 24.6% → 20.7% on conversational clips (vs the earlier 120M model) |
| Short single words in Marathi speech | Decoder retrained on public IndicVoices clips only | One-word clips right 270 → 351 of 467; blank results 128 → 5; sentence error rate unchanged |
| English speech recognition | NVIDIA Parakeet TDT 0.6B v2 | Word error rate 48.6% (Whisper small) → 25.7% on 16 call clips |
| Marathi punctuation | AI4Bharat Cadence-Fast | Questions and sentence ends restored before translating |
| Culture layer, rule fixes, loanword list | Written by hand or built automatically from public word lists | No private data; regional village detail was removed (see below) |
| Claude translation | Generic ruleset in `assets/claude/ruleset.md` | Same model and output format; the family-specific sections are gone (below) |

## What was removed, and how to get it back

### 1. Family-tuned Marathi → English translator

- **What it was:** IndicTrans2 indic-en dist-200M fine-tuned on about 830 of the family's dictated Marathi messages, each paired with Claude's English (repeated 4 times in training), plus 3,000 general sentences rewritten into the local dialect and 6,000 plain general sentences with punctuated English. 2 epochs, learning rate 3e-5.
- **Gain:** on held-out family messages, chrF++ 40.9 → 46.5 (dictated), 34.2 → 44.5 (unpunctuated). Questions kept as questions: 21 → 67 of 84. Public conversational test (IN22-Conv): 58.2 → 57.4, so general quality held.
- **Public build:** the stock model.
- **Recover it:** collect your own pairs (step A below), then:
  ```
  python tools/retrain/finetune_indictrans2.py --model indictrans2-indic-en-dist-200M --direction mr-en \
      --pairs my_pairs.jsonl --repeat 4 --general general.tsv --general-n 6000 --out mr_en.pt
  python tools/model-pack/export_indictrans2.py indictrans2-indic-en-dist-200M out/indictrans2 --weights mr_en.pt
  ```
  Then copy the vocab and tokenizer files into `out/indictrans2` and rebuild the pack (see [model-pack.md](model-pack.md)). One lesson from the private version: general data with lower-case, unpunctuated English made things *worse*. Use punctuated English.

### 2. Casual English → Marathi translator

- **What it was:** IndicTrans2 en-indic dist-200M fine-tuned on the family's English messages paired with Claude's everyday Marathi for them (×3), the family's own Marathi messages paired with their English, and 3,000 general pairs.
- **Gain:** chrF++ 45.6 → 51.4 on held-out messages. Casual words (the way people actually talk) went from 0.5 to 3.1 per 100 words. Watch for regressions: one domain word ("dressing changes") got worse.
- **Recover it:** the same scripts with `--direction en-mr --repeat 3`. Claude's Marathi for your own English makes good training targets. Ask Claude for relaxed, everyday spoken Marathi, as in the ruleset.

### 3. Names, places and dialect in the Claude ruleset

- **What it was:** the private ruleset named the user and their relatives, explained who is who, listed the home village and nearby towns, described the local dialect (for example progressive "-ऊ राहिलो" for "-त आहे", लय for खूप), and gave about 15 known voice-typing errors for names.
- **Gain:** names stopped being swapped for common words, relatives were addressed correctly, and dialect messages were understood. This was the single most noticeable fix for Claude translations of family messages. It wasn't measured as a score.
- **Recover it:** fill in the commented sections at the end of `assets/claude/ruleset.md`, or your relay's ruleset ([adapting.md](adapting.md), section 2).

### 4. `family.tsv` (names for the offline translator)

- **What it was:** a short list of relatives and places with their Marathi and English spellings and known mishearings.
- **Gain:** names kept as names instead of being translated as words, the right case endings, names put back together after the recogniser split them, and the same spelling every time.
- **Recover it:** [adapting.md](adapting.md), section 3.

### 5. Regional detail in the culture dictionary

- **What it was:** about 25 talukas, villages and city areas around the family's home district.
- **Recover it:** add your own area's places ([adapting.md](adapting.md), section 4).

### 6. Learned mishearing fixes

- **What it was:** a weekly job compared what the recogniser heard with Claude's cleaned version, using the family's opted-in logs, and published word groups that were misheard again and again.
- **Recover it:** run your own relay with log uploads switched on, then build `asr-fixes.txt` from the `asr_clean` rows ([adapting.md](adapting.md), sections 5 and 6).

### 7. Weekly retraining and log review

- **What it was:** each week, opted-in logs and translation pairs were reviewed. A frozen test set was kept apart. The translators were retrained when there were at least 40 new lines in a direction, and a new pack was shipped only if the test score improved. It also reported spending and phone problems.
- **Recover it:** the loop is: collect (relay) → split off a test set by day, never by random line → fine-tune (section 1 or 2) → score on the frozen test → ship a new pack only if it is better → push the pack to phones through the relay manifest (`/v1/pack/manifest`). The scripts in `tools/retrain/` cover the fine-tune and the export.

## Step A: collecting your own pairs

Good pairs matter more than many pairs. Everything below should be your own data, or used with permission.

1. **From the app with a relay:** switch on "Help improve offline translation" on the phones that agree. Each translated line is saved with Claude's translation next to the offline one, uploaded daily to your private logs repository.
2. **From chats you already have:** paste a message and ask Claude for a natural translation in the style your ruleset describes. Check it, then save it as `{"en": "...", "mr": "..."}`.
3. **Hold out a test set first:** take whole days or whole conversations, never random lines from the same day, or the score will look better than it is. The private version froze its test set before the first retrain, and every later model was scored on it.
4. **Score with chrF++** (sacrebleu) on the held-out set, and also count questions kept as questions. The private version found that the question/statement mix-up mattered most to real users.
5. **Never put the pairs, the test set or the tuned model in a public place** if they came from private conversations. A model can repeat sentences it was trained on.

## Step B: retraining speech recognition on your own voices

The short-word fix shows the pattern. Only the three small decoder files of IndicConformer (`rnnt_enc`, `rnnt_pred`, `rnnt_joint`) were retrained, on public clips, and the 650 MB encoder stayed the same. With your own opted-in voice clips (relay setting "Share my voice") the same approach can teach it your family's names and accent. Keep a held-out set of clips, and check both one-word and sentence error rates before shipping. The private version's retraining script for this was not kept in a publishable form. This is the main gap in the tooling here, and a contribution would be welcome.
