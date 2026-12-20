# Privacy policy: Gappa group relay run by {{OPERATOR}}

This policy covers the Gappa relay run by **{{OPERATOR}}** (contact: {{CONTACT}}) for a small private group. It does not cover Gappa used without a relay; see the app's own PRIVACY.md for that.

*Operator: edit relay/PRIVACY-TEMPLATE.md so that it matches exactly what you switched on, set OPERATOR_NAME and OPERATOR_CONTACT in wrangler.toml, and redeploy before inviting anyone. This line should not appear on a deployed relay.*

## What passes through the relay

- **Text you translate with Claude.** The phone sends the text, the speaker's first name, and a little conversation context to the relay, which forwards it to Anthropic and returns the translation. Speech is turned into text on the phone; audio is never sent for translation. The relay does not store the text. Anthropic handles it under its own commercial terms.
- **Gappa Chat messages** (if the group uses chat). Messages are kept on the relay only until every phone in the chat has received them, and at most 30 days. They are not end-to-end encrypted: the relay operator's Cloudflare account could read them while they wait.
- **Calls** (if switched on). Call setup goes through the relay. Audio and video go directly between phones, or through a TURN server when a direct path is not possible. Captions are translated through Claude like other text.

## What the relay keeps

- Each person's name, an access code, the phone's random device id, approval status, and monthly spending counts.
- The last few request summaries per phone (time, size, model, result), for troubleshooting. No message text.
- Problem reports a person sends from the app.

## Optional uploads (each person chooses, all off by default)

- **Diagnostics**: app events and errors, no message text.
- **Translation pairs** to improve the offline translator: the original and corrected text of messages. This can include what other people wrote to you. Only switch this on if the people you talk with agree.
- **Voice clips** of your own speech, for improving recognition.

Uploads go to a private repository that only {{OPERATOR}} can read. Ask {{CONTACT}} to see or delete what was uploaded about you, or to remove your access.

## Changes

{{OPERATOR}} will tell the group before changing what is collected.
