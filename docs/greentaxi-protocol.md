# Green Taxi: the client API Kodama uses

Read from the Android app `taximaster.tmtaxicaller.id3435` ("Green Taxi")
18.1.0, package `com.taximaster.taxophone`. The app is a white-label build of
Bitmaster / Taxophone, TaxiMaster's taxi-caller client; the company behind this
build is Greencar.me doo (Montenegro, id `3435`).

Every endpoint path and header name is a native string: the Retrofit layer
passes the full URL and the header names from `TaxophoneApiParamsKeeper`, whose
~125 methods are `native` and return strings the app XOR-decodes (`^0x2E`) at
run time from a packed `.rodata` pool in `libnative-lib.so`. The names below
are those decoded strings. There is **no request signing** — no HMAC, MD5 or
SHA over the request anywhere in the native lib or the `com.taximaster` Java.

The sign-in start was checked against the live service on 2026-12-22, from a
Montenegro mobile address, through `get_group` and `start_auth` (both answered
`code:0`). `check_auth` and the order calls were not reached: the verification
SMS never arrived, so those parts are as read from the client, not confirmed on
the wire. Points marked **(live)** were seen in a real response.

## Hosts

Base URL, assembled from `strings.xml` as `https://%s:%s/taxi_caller_api/%s/`:

```
https://relay-rus.platform.taximaster.ru:8089/taxi_caller_api/1.18/
```

`relay-rus.platform.taximaster.ru` is TaxiMaster's gateway; `8089` is
`service_port`, `1.18` is `api_version`. A demo toggle switches the host to
`relay-rus.tm.taxi` with an empty port; Kodama does not use it. Other hosts the
app talks to but Kodama does not: push `https://pushapi.platform.bitmaster.ru`,
payment `https://pay.platform.taximaster.ru`.

No certificate pinning. `network_security_config.xml` allows cleartext for
`bitmaster.ru`, `taximaster.ru` and `tm.taxi`, but the API is called over HTTPS.

## Headers on every call

The app's OkHttp interceptor sets each header if absent; `X-Auth` is added per
call by Retrofit once signed in. Kodama sends the same set **(live:** the
server accepted these on `get_group` and `start_auth`**)**:

| Header | Value |
|---|---|
| `Accept` | `application/json` |
| `X-Application-Id` | a random UUID, made once and kept per account |
| `X-Device-Id` | a random UUID, made once and kept per account |
| `X-Platform-Id` | `taximaster` |
| `X-Client-Type` | `taxophone` |
| `X-Session-Id` | a UUID made once per process |
| `X-Request-Number` | a counter, `+1` per call |
| `X-App-Version` | `18.1.0` |
| `X-OS-Version` | Android's release, e.g. `17` |
| `User-Agent` | `TMTaxiCaller/18.1.0 (<brand> <model>; Android <os>; Scale/<density>)` |
| `X-Group-Key` | `ac4a37d2-7a07-4f20-a5eb-a4126b2c292d` (the `virtual_services_list_key` constant) |
| `X-TM-Key` | the company's TM key, from `get_group` (see below) |
| `X-Auth` | the auth token itself, no scheme prefix, once signed in |

The app also decodes `X-Request-Alg` and `X-Request-Key` strings; these are
static, not computed, and were not needed — Kodama omits them and the two calls
above still succeeded.

**`X-TM-Key` is required on every call, sign-in included.** A call without it
answers `200` with `{"code":201,"descr":"Отсутствует заголовок X-Tm-Key",
"data":{"x-tm-key":"is missing"}}` **(live)**. `get_group` is the one call
exempt, so it must run first.

The envelope is always `{"code", "descr", "data"}`. `code` `0` is success;
`code` `187`, or HTTP `401`, means the token is gone — the app re-runs the
sign-in, it has no refresh call.

## Sign-in

1. **`GET get_group`** — carries `X-Group-Key`, no `X-TM-Key`, no `X-Auth`.
   Returns the company and its TM key **(live)**:

   ```json
   {"code":0,"descr":"","data":{"group":{
     "title":"id3435",
     "tm_keys":[{"tm_key":"b5297ef3f2ded89a91569a4e4add4857-3435",
                 "title":"id3435","company_name":"Greencar.me doo",
                 "geo_objects":[{"name":"Bar","latitude":42.1026,"longitude":19.1004,…}],
                 "options_timestamp":…,"crew_groups_timestamp":…}],
     "demo_tm_keys":[],"can_use_limited_mode":true,
     "options":{"use_yandex_metrika":true,"yandex_metrika_api_key":"…"}}}}
   ```

   The TM key is `data.group.tm_keys[0].tm_key`, a `<32-hex>-<companyId>`
   string. It is per company and must be read here, not hard-coded; it then
   goes in `X-TM-Key` on every later call.

2. **`GET start_auth`**, query `name=`, `phone=<+E164>`, `login=`, `password=`,
   `user_agreements=`. Answers `{"code":0,"descr":"OK","data":{}}` **(live)** —
   this means the SMS was sent, **not** that the sign-in is done. The token is
   present here (`data.auth_token`) only when the account needs no verification.

3. **`GET check_auth`**, query `phone=<+E164>`, `code=<sms>`. Returns
   `data.auth_token` on `code:0`. *(Read from the client; not reached live.)*
   The token is stored and sent as `X-Auth` thereafter.

   Two one-shot variants exist for the verification-disabled path, `fast_auth`
   and `finish_auth`; Kodama does not use them.

Kodama makes `X-Application-Id` and `X-Device-Id` once at sign-in and keeps
them with the account, as the app keeps its `AppId` and `AgreementsId`.

## Orders

*(Read from the client; not confirmed live — no order was placed.)*

- **`GET get_my_orders`**, query `only_taxophone_orders=true`,
  `order_ids=<csv or empty>`, `vtm_key=<tm key>`, `need_route=false`,
  `need_check_polls=true`, and several `need_*=false`. Kodama reads
  `data.orders[]` as `{order_id, state}` and `data.need_pass_polls`.
- **`GET get_order_state`**, query `order_id`, `vtm_key`, and the same `need_*`
  flags. `data.state` is the order's state.

`state` is a flat enum (the app's `CreatedOrder`):

| State | Meaning (Kodama's reading) |
|---|---|
| `new` | order placed |
| `waiting_confirm` | waiting for confirmation |
| `waiting_hold` | holding the payment |
| `in_queue` | looking for a car |
| `pay_type_defined` | payment type set |
| `calc_completed` | fare calculated |
| `crew_assigned` | car assigned |
| `crew_at_place` | car has arrived |
| `moving_to_source_address` | car on the way to pickup |
| `client_inside` | on the trip |
| `driver_refused` | driver declined |
| `aborted` | cancelled |
| `finished` | trip finished |

Kodama treats `finished`, `aborted` and `driver_refused` as terminal (ring
once, then forget) and the rest as under way. There is **no cancelled-order
field**: an order that leaves the list simply loses its notification.

## Live updates

Polling, not a socket. The order responses carry `need_pass_polls`, which the
app uses to toggle extra `get_polls` / `poll_answer` traffic; there is no fixed
client poll timer. Kodama ignores the poll machinery and asks `get_my_orders`
every 120 s, every 20 s while an order is under way, with one notification per
order updated in place.

## Push

The app's own live updates come through Firebase (`FcmMsgListenerService`),
with `type` values `orderState`, `client_message`, `chat_message`,
`operator_chat_message`, `client_order_message`, `balance_changed`,
`mass_client_poll`, `client_news` and keys `order_id`, `state`, `vtm_key`,
`account_kind`, `poll_type_id`. Kodama does not use push — it keeps its own
connection and polls instead.
