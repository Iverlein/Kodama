# Pachca's client protocol

Read on 2026-12-21 from Pachca's Android app 2.75.2 and checked against the
live service. This is the private API the app uses, not Pachca's public bot
API (`api.pachca.com/api/shared/v1`), which workspace administrators can
restrict and which sees only a bot's own chats.

## Requests

Base `https://api.pachca.com/api/v3/`. Headers: `platform: android`,
`x-api: true`, `x-version: 3.14`, a User-Agent of
`<manufacturer> <product>; <android release>; <app version>`,
`Authorization: Bearer <session jwt>`, and for anything about the person
`user-id: <profile id>` (without it: 400 «Не указан user-id в заголовке
запроса»). Some answers wrap their payload in `data`, some do not.

## Sign-in by QR

A signed-in Pachca shows a QR code for `https://app.pachca.com/qr#<code>`.

1. `POST auth/qr/claim` `{"code", "device": {"name", "platform": "Android", "app_version"}}`
   → `{"data": {"claim_token", "status": "claimed", "interval", "expires_at", "verification_digits"}}`.
   The signed-in device then asks the person to confirm, showing the digits.
2. `POST auth/qr/token` `{"claim_token"}` every `interval` seconds:
   202 `{"data": {"status", "interval", "expires_at"}}` while waiting, 200
   `{"jwt", "account_id", "is_new"}` once confirmed. The jwt carries no
   expiry; the session shows in Pachca's list of devices.

## The profile

`GET workspaces` (no `user-id` needed) → `data[0].workspaces[0]`:
`actual_profile` has `id` (the profile id), `jwt` (for the socket, issued
afresh on each call), `token` (32 characters) and `workspace_ids`;
`profile` has `nickname` and `display_name`.

## The socket

Socket.IO (Engine.IO 4) at `https://wss.pachca.com`, path `/socket.io`,
WebSocket transport, query
`token=<actual_profile.jwt>&workspace_ids=<comma list>&device_id=<random uuid>`.
The server pings every 25 s (timeout 20 s). After connecting, emit
`subscribe` with `/activity/<profile id><actual_profile.token>` and
`/device/<session jwt>`.

Everything arrives as the event `activity`, one JSON object with `id`
(a ULID), `created_at`, `key` and the payload:

| key | payload |
| --- | --- |
| `message.created` | `trackable`: `message_id`, `chat_id`, `user_id`, `parent_entity_type` (`discussion` or `thread`), `created_at` |
| `chat.read` | `chat_id`, `user_id` (who read it) |
| `chats.read_all` | |
| `notifications_snooze.updated` | `until` |
| `user.presence`, `user.online`, `user.offline` | `user_id`, `status`, `last_seen` |

Others seen in the client: `message.updated`, `message.deleted`,
`message.reactions`, `chat.update`, `chat.notify_scope_updated`,
`user_settings.update`, `thread.create`, `task.*`. The socket also emits
`device_expired` when the session is ended.

## Reading what an event names

- `GET messages/<id>`: `text`, `markup`, `user_id`, `chat_id`,
  `created_at`, `deleted_at`, `display_name` (set for bots that post under
  another name), attachment counts, `voice_content`, `sticker`, `forwarding`.
  A mention is `<@id>` when sent and comes back as `@Display Name` in
  `text`, with `{"style": "mention", "start", "end", "attributes": {"id", "type": "user"}}`
  in `markup`.
- `GET messages?chat_id=<id>&per=<n>`: the newest *n* messages, oldest first.
- `GET chats/<id>`: `name`, `personal`, `personal_interlocutor`,
  `muted`, `mentioned` (stays set until read), `unread_messages_count`,
  `last_read_message_id`, `last_message_at`, `parent_entity_type`.
- `GET chats/unread_ids` → `{"data": [chat ids]}` (muted chats are not
  listed).
- `GET users?ids[]=<id>` → `{"data": [user]}`; `GET users/<id>` is 404.
- `GET notifications/settings` → `{"data": {"chats", "personal_chats",
  "threads", "reactions", "tasks", "video_calls"}}`, each `on`, `off` or
  `only_mentions`.
- `GET notifications/snooze` → `{"data": {"until": null | ISO time}}`.

## Opening a chat

Pachca's app handles `https://app.pachca.com/...` links (verified app
links); Kodama opens `https://app.pachca.com/chats/<chat id>?message=<message id>`
with the package set to `com.pachca.app`.

## Network

Pachca's servers drop many connections from some datacenter ranges; a client
behind a VPS may need another exit.
