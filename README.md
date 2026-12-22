# Kodama 木霊

Kodama brings you the notifications of Android apps that deliver them only
through Google Play services or a vendor's push service (RuStore, HMS). On a
phone without those, such as plain LineageOS or GrapheneOS without sandboxed
Play, these apps stay silent until you open them. Kodama signs in to the
service as a device of its own, keeps one live connection to it, and posts a
notification for each message; a tap opens the message in the service's own
app.

The name is the spirit that lives in an old tree and answers from it as an
echo: Kodama repeats, on your phone, what was said elsewhere.

## Connectors

| Service | App | Sign-in | What rings |
| --- | --- | --- | --- |
| [Dodo Pizza](https://dodopizza.com) | `ru.dodopizza.app` | your phone number and the code Dodo sends by SMS; Dodo refuses sign-in from VPN addresses | one notification per order, updated as it is cooked, packed and brought; a captcha Dodo asks for comes as a notification to solve |
| [Glovo](https://glovoapp.com) | `com.glovo` | your email and password, then the code Glovo sends by SMS, WhatsApp or a call; Glovo refuses sign-in from VPN addresses | one notification per order, updated in place with Glovo's own wording, ringing as it is confirmed, prepared, picked up and delivered |
| [Pachca](https://pachca.com) (Пачка) | `com.pachca.app` | the QR code that Pachca on a computer shows for signing in on a phone | what your Pachca notification settings let through: chats, personal chats, threads, mentions in muted chats, snooze |

Kodama is not affiliated with any of these services. A connector talks to a
service's private client API, as its own app does, and may stop working when
the service changes it.

## How it works

- **One foreground service** holds a connection per account. Android keeps a
  socket open through Doze only for an app that runs a foreground service and
  is exempt from battery optimisation; Kodama asks for both on its first screen.
  The ongoing notification sits in a channel of minimal importance, so it stays
  out of the status bar.
- **Accounts are stored sealed** with an AES key held in the Android Keystore;
  backups are off. Nothing goes anywhere but to the service itself: there is
  no Kodama server.
- **Notifications** use one channel per account, so each service keeps its own
  sound and importance, and one conversation-style notification per chat that
  stacks its recent messages. Reading the chat anywhere else clears it.
- **Reconnects** follow the network: a new default network restarts every
  connection at once; otherwise the socket backs off up to a minute, and a
  connection that keeps failing starts over from a fresh profile. Messages
  that arrived while the link was down are caught up from the service's
  unread list.

## Adding a connector

A connector lives in `app/src/main/java/io/github/iverlein/kodama/connector/<id>/`
and implements `core/Connector.kt`:

1. `signIn(context, input, onStep)` turns what the person scanned or pasted
   into a `NewAccount` (a label, a secret, extras); `onStep` shows what to
   do meanwhile (confirm on another device).
2. `connect(context, account, sink)` returns a `Connection` with `start`,
   `stop` and `kick` (the network changed). It reports to the `Sink`:
   `post(Note)` for a message, `dismiss` when a conversation was read
   elsewhere, `state` for the account's link, `saveExtras` for a cursor to
   keep across restarts.
3. Register it in `core/Connectors.kt`, add the service's app to
   `<queries>` in the manifest, and its strings to `values/` and
   `values-ru/`.

Decision rules that need no Android (whether a message rings) belong in a
pure object with JVM unit tests, like `PachcaRules`. What a service's
protocol looks like goes into `docs/<id>-protocol.md`.

## Working on a connector

`tools/pachca_probe.py` signs in to Pachca by QR as a device of its own, reads
any client API path and prints what the realtime socket delivers, with tokens
redacted; `--help` says how. `tools/glovo_probe.py` signs in to Glovo as its
app does and reads the order and tracking calls. A new connector gets its own
probe beside it.

## Building

JDK 21, Android SDK 37.

```bash
./gradlew :app:testDebugUnitTest      # rules
./gradlew :app:assembleRelease        # app/build/outputs/apk/release/
```

The release build is signed with the local debug key for testing; F-Droid
signs its own.

## Licence

GNU General Public License, version 3 (GPL-3.0-only); see `LICENSE`.
