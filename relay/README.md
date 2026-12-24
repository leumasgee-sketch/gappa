# Gappa group relay (optional)

Gappa works without a relay: each phone translates offline, or uses Claude with its owner's own API key. A relay is for one person (the "admin") who wants to give relatives Claude translation without handing out an API key. It also adds the group features.

It's a [Cloudflare Worker](https://developers.cloudflare.com/workers/). **Treat it as sample infrastructure:** it ran for one family, has had code reviews but no security audit, and comes with no support. If you run one, you are its operator: you pay for the Anthropic and Cloudflare use, and you are responsible for your group's data. It gives you:

- **Group codes:** each person gets a personal code (`rtf-…`) instead of a key. The relay forwards their requests to Anthropic with the admin's key, which stays in the Worker. It sets the model for each person and keeps a monthly spending cap per person (default $3) and for the whole group.
- **Access requests:** a new phone asks for access from setup. The admin approves or denies it on `/admin`.
- **Shared ruleset:** one Claude ruleset for every phone, edited on `/admin` (see [docs/adapting.md](../docs/adapting.md)).
- **Gappa Chat:** a translated group and one-to-one chat. Messages are held only until every phone has them, at most 30 days.
- **Calls** (off unless you switch them on, see below): video and voice calls with live translated captions.
- **Log uploads, models and fixes:** opted-in diagnostics, translation pairs and voice clips go to a private GitHub repository. Phones are offered newer model packs and the mishearing fix list.

Message text passes through and isn't stored, except chat messages waiting to be delivered (not end-to-end encrypted). The relay serves a privacy policy at `/privacy`, made from [PRIVACY-TEMPLATE.md](PRIVACY-TEMPLATE.md) with your `OPERATOR_NAME` and `OPERATOR_CONTACT` filled in. **Edit the template to match what you actually switch on, regenerate `privacy.js` (see its first line), and deploy before inviting anyone.** If people opt in to sharing translation pairs, those include what others wrote to them, so agree on it as a group.

## Deploy

You need a Cloudflare account, an Anthropic API key, and Node.js on your computer.

```
npm install -g wrangler
cd relay
wrangler login
wrangler kv namespace create RELAY       # put the printed id into wrangler.toml (KV_ID_PLACEHOLDER)
wrangler secret put ANTHROPIC_API_KEY    # your Anthropic key
wrangler secret put RELAY_ADMIN_TOKEN    # a long random password for /admin
wrangler deploy
```

Then open `https://<your-worker>.workers.dev/admin`, sign in with the admin password, and add people. The password is kept only for that browser tab. Build the app with your relay's address and the public model repository:

```
./gradlew assembleSideloadRelease -PclaudeRelayUrl=https://<your-worker>.workers.dev -PmodelRepo=<owner>/<repo>
```

`-PmodelRepo` is where phones download the first model pack (a public GitHub release, see [docs/model-pack.md](../docs/model-pack.md)). To host packs yourself instead, set `MODELS_REPO` and `MODELS_TOKEN` (below) and leave `-PmodelRepo` out; then the first download and later updates both come through the relay. Phones can enter a different relay address later in Settings › Family relay address, but that only changes where Claude requests go: model downloads always use the address the app was built with.

### Calls

Calls need two switches, both off by default:

1. Build the app with `-Pcalls` (adds the call screens and permissions).
2. In `wrangler.toml`, set `CALLS_ENABLED = "1"` under `[vars]` and deploy.

Phones on strict networks (many mobile networks) also need a TURN server: set `TURN_KEY_ID` and `TURN_KEY_TOKEN` (Cloudflare Realtime TURN; it has a free monthly allowance, then charges per GB).

**Before inviting anyone:** set a monthly spend limit on your Anthropic key in the Anthropic Console as a backstop. Then send one real translation through the relay and check that it comes back from Claude, not from the offline fallback.

## Optional settings

Worker secrets (`wrangler secret put NAME`):

| Name | For |
|---|---|
| `LOGS_TOKEN` + var `LOGS_REPO` (`owner/name`) | Opted-in log uploads into a **private** GitHub repository (fine-grained token, Contents read and write, that repository only) |
| `MODELS_TOKEN` + var `MODELS_REPO` | Serving model packs, `models/family-latest.json` (the current pack) and `models/asr-fixes.txt` from a repository. A read-only token is enough. Pack tags must start with `packs-` |
| `FCM_SERVICE_ACCOUNT` | Instant chat notifications through Firebase Cloud Messaging (Play build). Without it, phones check every 15 minutes or keep their own connection |
| `TURN_KEY_ID`, `TURN_KEY_TOKEN` | Cloudflare Realtime TURN credentials for calls |

Variables (`[vars]` in `wrangler.toml`): `OPERATOR_NAME` and `OPERATOR_CONTACT` (shown in the privacy policy), `CALLS_ENABLED`, `TEST_DEVICES` and `TEST_VIEWERS` (comma lists of names whose phones are only visible to each other, for test phones), and `HELP_OWNERS` (comma list of first names whose phones are told at once when someone asks for setup help; empty = only the admin page).

For Firebase push you also need your own Firebase project. Put its `google-services.json` in `app/` before building the `play` flavour. Don't commit it.

## Endpoints

The app uses `/v1/messages` (Claude, same format as the Anthropic API), `/v1/request` (access requests), `/v1/ruleset`, `/v1/report` and `/v1/logs/*` (uploads), `/v1/pack/*`, `/v1/asr-fixes` and `/v1/app/latest` (downloads), and `/v1/chat/*` (chat and calls). The admin page is `/admin` and its API is `/admin/api/*`.
