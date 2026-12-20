# Privacy: Gappa (public build)

This describes the app as published here, with no relay configured. If someone gives you a build that uses their relay, their policy applies too. A relay serves it at `/privacy`; [relay/PRIVACY-TEMPLATE.md](relay/PRIVACY-TEMPLATE.md) is the template its operator fills in.

## On the phone

- Speech is turned into text **on the phone**. Audio is never sent anywhere for translation. The resulting text is treated like typed text below: if Claude is on, it goes to Claude.
- Translation history, corrections, learned words and settings are kept **only on the phone**. Turning history off deletes it.
- WhatsApp: if you turn on WhatsApp translation and give notification access, the app reads notifications from the contacts you choose, on the phone, to show a translation. It doesn't read anything else and doesn't contact WhatsApp.
- Clipboard: when you open the app, it looks at copied text to offer a translation (and to spot a pasted group code). Nothing from the clipboard is kept or sent unless you translate it.

## What leaves the phone

- **Model download:** the one-time model pack comes from GitHub (a public release). GitHub sees your network address, as for any download.
- **Claude translation (only if you add your own Claude API key):** the text you translate goes to Anthropic over HTTPS, under your own Anthropic account, automatically for each line once a key is set. With it go the previous few lines of that conversation for context, the speaker's first name you gave in setup, and the region set in the build. WhatsApp notifications you chose to translate are included, which means what other people wrote to you. Anthropic's privacy policy and commercial terms apply. "Translate offline only" in Settings stops this completely.
- Nothing else. No analytics, ads or tracking, and no account with the app's authors.

## With a relay

If a relay address is set, the extra options it offers (diagnostics, translation pairs, voice clips, Gappa Chat, calls) are each explained in the app and in the relay's own policy. Every sharing option is off until the person holding the phone turns it on. Translation pairs can include what other people wrote to you, so agree on it with them first. Gappa Chat messages wait on the relay until delivered and are not end-to-end encrypted.

## Children

The app is not designed for children.
