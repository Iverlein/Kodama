# Kodama — context for assistants

An Android app that delivers the notifications of apps that push only through
Google or a vendor store, by keeping its own connection to each service.
`README.md` says what it does and how a connector is built; read it first.

## Layout

| Path | What |
| --- | --- |
| `app/src/main/java/io/github/iverlein/kodama/core/` | Connector API, account store (Keystore-sealed), the foreground `BridgeService`, `Notifier`, the tap trampoline `OpenActivity`, boot receiver |
| `app/src/main/java/io/github/iverlein/kodama/connector/<id>/` | One service each: its API client, its connection, its pure rules |
| `app/src/main/java/io/github/iverlein/kodama/ui/` | Compose screens: accounts, sign-in (QR scan or pasted link) |
| `app/src/test/` | JVM tests of the pure rules |
| `docs/` | Each service's protocol as it was read from its client |
| `art/icon/` | The painted icon originals |
| `fastlane/metadata/android/` | F-Droid listing, English and Russian |

## Rules

- **No proprietary libraries**: nothing from Google Play services, Firebase,
  HMS or RuStore; the app must build on F-Droid. Check a new dependency's
  licence and its own dependencies.
- **Strings in English and Russian**: every new string goes to `values/` and
  `values-ru/`; the Russian is written for people, not word for word.
- **Never put a real account, token, user id or message into the repository**,
  tests and docs included. Test data is invented.
- **A connector's decisions are tested**: whatever decides whether a message
  rings is a pure function with a unit test.
- **Pictures are painted, never drawn in code**: icons and art are ordered from
  the image model and kept as originals in `art/`.
- Commit messages: short subject, a body on cause and evidence; no assistant
  signature or attribution of any kind.

## Testing

On an emulator without Google services (an AOSP image). Some services filter
datacenter addresses: when the machine's traffic leaves through a VPS, give the
emulator an HTTP proxy that exits elsewhere (`adb reverse` a local port, then
`adb shell settings put global http_proxy 127.0.0.1:<port>`; clear it with
`:0` afterwards).
