# Contributing

Gappa is published as a frozen, as-is snapshot with no support. Issues and pull requests may never get an answer; the best way to improve it is to fork it and make it yours. If you do open one anyway, these rules apply:

- **Never include private data** in an issue, pull request, log or test: no real names, phone numbers, chat messages, voice clips, relay addresses, codes or keys. Use made-up examples.
- Describe what you changed and how you tested it (the pull request template has the headings).
- Keep the existing code style. Small, focused changes are easier to review than large refactors.
- Unit tests: `./gradlew :app:testSideloadDebugUnitTest`. Add a test for any rule you add to the culture layer.
- Model changes: say where the data came from and its licence, and give before/after scores on a held-out set (see [docs/recovering-quality.md](docs/recovering-quality.md)).

Ideas that would help most: a reusable speech-recognition fine-tuning script (see the end of docs/recovering-quality.md), more regional entries for the culture dictionary, and testing on low-memory phones.
