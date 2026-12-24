# Changelog

## 1.0.2

From the family app's internal versions 2.1.5-mr.123 to mr.139. Same model pack.

- Words the Marathi speech model wasn't sure of are underlined in the message box and the Translate screen, so you know what to check. Editing a word removes its underline. The marks are never sent or saved.
- Phrase fix for learners: on phones whose language isn't Marathi, a short Marathi line that nearly matches one of 640 common phrases (public sources only) becomes that phrase. Native speakers' phones are never changed.
- Phones under 5.2 GB RAM: only the speech model and offline translator actually needed are loaded, and the other language's speech model is closed before switching. This stops Android closing Gappa on 3 GB phones.
- Relay builds: phones without push ask the relay far less often while the live link is up; group chats get a live link too. The app can install a small speech-model update (a "patch") offered by a relay.
- Changing My language restarts Gappa, so every screen, notice and voice switches cleanly (you're asked first; not during a call).
- Listen, Play and Slower ignore quick repeat taps, the phone's voice is warmed up when a chat opens, and you're told when the phone has no voice for that language.
- Calls (relay builds): untranslated words never flash up as captions; a phrase the recogniser wasn't sure of is heard again by the other language's recogniser on phones with enough memory, and the better result wins; the live link reconnects at once after the relay's hourly access check, and a ring is delivered before an old link is closed.
- Chats: text you haven't sent is kept when you leave a chat; a message still goes out if you leave right after tapping Send; "2 hours ago"-style times follow My language.
- Calls (relay builds): a new call screen with their picture on top (left when sideways) and the whole conversation below in large letters, with a bar you drag to share the space (remembered per person); low service mode (automatic on a weak line, plus a button) drops the picture and keeps voice and captions; optional read-aloud of their words, which goes with hold-to-talk; the hold-to-talk button says when your words have arrived on their screen; calls work on 2 GB phones (the other phone writes down the words).
- Relay builds: "Ask for setup help" in Settings lets the relay operator adjust this phone's Gappa settings from the admin page for 24 hours, only after the person taps Allow; every change shows on the phone and can be undone. The relay privacy template describes it. Hidden without a relay, as is "Report a problem".
- Play builds: Settings › Version opens Google Play to check for an update. Sideload builds keep updating as before.
- Model updates run one at a time.
- Relay builds with "Share my voice" on: the message box mic's clips (your own language only) are kept too, without Claude's text.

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
