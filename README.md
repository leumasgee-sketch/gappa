# Gappa (गप्पा): Marathi ⇄ English translator for Android

Gappa is a Marathi ⇄ English translator for everyday conversation with family and friends. It works fully offline on the phone, and can optionally use Claude (Anthropic's AI) for better translations when you're online.

It is a fork of [RTranslator](https://github.com/niedev/RTranslator) by Luca Martino, rebuilt around Marathi. It started as one family's app for talking with relatives in rural Maharashtra. For this public version the family's private data (names, messages, voice, keys and addresses) was scrubbed out as carefully as an automated scan and two independent reviews could manage, and it runs only on public models and data. The [Adapting Gappa](docs/adapting.md) guide shows how to tune it to your own people and region.

## Made with AI, and proud of it

I'm not a programmer. I wrote none of this code by hand. Gappa was built entirely through conversations with AI: Claude (Anthropic) wrote the code, trained and converted the models and ran the builds, and ChatGPT reviewed the work along the way. My part was the idea, the decisions, and a lot of testing with my family.

I'm not apologetic about that. I'm happy with what I made, and my family uses it every day. If AI-built software bothers you, this isn't the project for you, and that's fine.

## What it does

- **Speak or type, in either language.** Marathi speech recognition (AI4Bharat IndicConformer 600M) and English speech recognition (NVIDIA Parakeet) both run on the phone. Translation runs on the phone too (AI4Bharat IndicTrans2), and Marathi punctuation is restored with AI4Bharat Cadence.
- **Optional Claude translation.** If you add your own Claude API key, each line goes to Claude for a more natural, culturally aware translation. The offline translation stays as the fallback when you have no signal. "Translate offline only" in Settings turns Claude off completely.
- **WhatsApp help.** It can show translations of incoming WhatsApp notifications from contacts you choose, translate text you copy, and translate voice notes you share to it. It does not modify WhatsApp or connect to WhatsApp's servers.
- **Culture layer.** A built-in dictionary of Maharashtra places, festivals, food, customs, kinship terms and idioms adds short notes and catches common mishearings. Kinship pickers and politeness settings help it choose the right Marathi forms. You can add your own entries.
- **Made for real phones.** Large-text, low-vision-friendly layout. The interface works in Marathi or English, and a step-by-step setup asks one thing per screen.
- **Optional group features** (need a relay you host yourself, see [relay/README.md](relay/README.md)): shared Claude access for relatives through per-person codes and spending caps, a translated family chat, and video and voice calls with live translated captions.

## Getting started

1. Install the APK from the [latest release](../../releases/latest) (Android 7 or newer, 64-bit ARM phone, about 4 GB RAM or more recommended).
2. Open Gappa and follow the setup. It downloads the offline models once, about 1.6 GB, on Wi-Fi.
3. Optional: paste your Claude API key when setup asks. Get one at [platform.claude.com](https://platform.claude.com). You pay Anthropic for what you use, typically cents a day for chat-sized messages.

To build it yourself, see [docs/building.md](docs/building.md).

## Status: an as-is snapshot

This is a frozen snapshot, shared as it is. There is no support, no promised updates and no one on call to answer questions. Forks are very welcome: take it and make it yours.

## Privacy

With no relay (the default), only two things ever leave the phone: the one-time model download from GitHub (GitHub sees your network address, as for any download), and, only if you add your own Claude key, the text you translate. That text goes straight to Anthropic together with the previous few lines for context, the first name you gave in setup and the build's region. Your history stays on the phone. See [PRIVACY.md](PRIVACY.md).

## What's different from the private family version

The family version learned from that family's own messages, names and dialect. All of that has been removed here, and the translators are the stock public models. [docs/recovering-quality.md](docs/recovering-quality.md) lists exactly what was removed, how much each part helped, and how to rebuild it for your own family or region.

## Documentation

- [Adapting Gappa to your people and region](docs/adapting.md)
- [Recovering quality after removing personal data](docs/recovering-quality.md)
- [The model pack: contents, licences, how to rebuild it](docs/model-pack.md)
- [Building the app](docs/building.md)
- [Hosting a relay for your group](relay/README.md)
- [Changelog](CHANGELOG.md) and [build notes](docs/build-notes.md)

## Licences and credits

App code: Apache License 2.0 (see [LICENSE.txt](LICENSE.txt) and [NOTICE.txt](NOTICE.txt)), based on RTranslator by Luca Martino. Models in the model pack carry their own licences (MIT for the AI4Bharat models, CC BY 4.0 for Parakeet and the IndicVoices data, and, because the punctuation model is built on Google Gemma, the Gemma Terms of Use for that folder). See [docs/model-pack.md](docs/model-pack.md).

Gappa is an independent project. It is not affiliated with or endorsed by Anthropic, AI4Bharat, NVIDIA, Google, Meta or WhatsApp.
