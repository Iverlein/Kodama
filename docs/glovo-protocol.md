# Glovo: the client API Kodama uses

Read from the Android app `com.glovo` 2026.51.0 (build 432130) and its
Delivery Hero tracking SDK 3.6.0. Sign-in was checked against the live
service on 2026-12-22 up to the second factor. The order calls below are as
the app makes them; their answers have not yet been seen for a real order.

## Hosts

- `https://api.glovoapp.com`: every Glovo call. One host for all countries;
  the country comes with the session and the order.
- `https://<country>.usehurrier.com/api/tui/v1/tracking/orders/<orderId>`:
  Delivery Hero's live tracking of one order, with the Glovo token.

CloudFront sits in front of `api.glovoapp.com` and refuses the sign-in calls
(`/oauth/token`, `/oauth/2fa/…`) from VPN and hosting addresses with an HTML
403 ("Request blocked."). The other calls pass from the same addresses,
`/oauth/refresh` and `/identity/v4/devices` included. Sign-in therefore has to
leave from a residential or mobile address.

## Headers on every Glovo call

| Header | Value |
|---|---|
| `Authorization` | the access token itself, with no `Bearer` |
| `Glovo-Device-URN` | the device's URN, see below |
| `Glovo-App-Platform` | `Android` |
| `Glovo-App-Type` | `customer` |
| `Glovo-App-Version` | `2026.51.0` |
| `Glovo-App-Build` | `432130` |
| `Glovo-App-Development-State` | `Production` |
| `Glovo-Client-Info` | `android-customer/2026.51.0-432130-Production` |
| `Glovo-API-Version` | `14` |
| `Glovo-Language-Code`, `Accept-Language` | a language, e.g. `en` |
| `Glovo-Device-OSVersion` | Android's version |
| `Glovo-Request-Id` | a new UUID per call |
| `Glovo-Request-TTL` | `20000` |

No request signing and no certificate pinning. The app adds location,
analytics and attribution headers; the order calls do not need them.

## Device

`POST /identity/v4/devices` registers the client:

```json
{"osVersion": "17", "appVersion": "2026.51.0", "androidId": "<16 hex>",
 "model": "…", "manufacturerId": "…",
 "extraDeviceInfo": {"screenWidth": 1080, "screenHeight": 2400, "timezoneOffset": -60},
 "fingerprints": [{"provider": "CWUID", "fingerprint": "<random UUID>"}]}
```

→ 201 `{"urn": "glv:device:<uuid>", "fingerprintsExpirationTime": <ms>}`.
Without at least one fingerprint Glovo answers a bare 400. The app sends
Incognia's; the web client also sends `CWUID`, a random client id, and that
alone is accepted. `timezoneOffset` is minutes, negated (UTC+1 is `-60`).
A call with an unknown URN answers 401 `device_urn_not_found`; the app then
registers again and repeats.

## Sign-in

1. `POST /oauth/token` `{"grantType": "password", "username": "<email>", "password": "…"}`
   → `{"access": {"accessToken", "refreshToken", "tokenType", "expiresIn"}}`,
   or for a new device `{"twoFactor": {"twoFactorToken", "expiresIn": 599}}`.
   A wrong password answers 401 `invalid_token`. The web platform's headers
   get a bare 403 for this grant; the app's are accepted.
2. `POST /oauth/2fa/phone_verification/start` `{"twoFactorToken", "selectedVerificationMethod": "SMS"}`
   sends the first code → `{"codeLength": 4, "phoneNumber": "<masked, last two digits>",
   "primaryVerificationMethod", "nextStep", "remainingTimeUntilNextStep",
   "availableVerificationMethods", "remainingTimeRestart", …}`. The app calls it
   once per token and always names SMS. It also sends a reCAPTCHA Enterprise
   and an Incognia token, both optional in the DTO; without them the call was
   answered 200 on the morning of 2026-12-22.
3. `POST /oauth/2fa/phone_verification/next_step` `{"twoFactorToken", "selectedVerificationMethod"}`
   sends the code again → the same timers and steps, without length and number.
   The app names the step in its button: `nextStep` of the last answer (`SMS`,
   `WHATSAPP`, or `TTS`, a voice call that reads the code out), or the first
   available method other than the one just used, and enables the buttons only
   after `remainingTimeUntilNextStep` seconds. No `nextStep` means nothing is
   left: only a new `/oauth/token` starts again. Seen without naming methods:
   SMS, then SMS again, then `TTS` offered. Repeating `start` instead ran the
   token out: the fourth answer had no next step and no methods.
4. `POST /oauth/2fa/phone_verification/validate` `{"twoFactorToken", "code"}`
   → `{"accessToken", "refreshToken", "tokenType", "expiresIn"}`.

Both `start` forms, with and without a method, answered 400 with `staticCode`
214353 ("Please, try again later") on the afternoon of 2026-12-22, after
several sign-ins that day. The app has no name for that code; a cool-down
is the likely reading, not a confirmed one. Named codes: 214344 wrong code,
214345 too many wrong codes, 214350 inactive verification, 214355 throttled,
214342 fraud.

The app's phone-number sign-in (`/v0/identity/flow/…`) needs a reCAPTCHA
Enterprise token and an Incognia token, which only a phone with Google
services makes; Kodama does not use it. The website's phone and email flows
end in the same `/oauth/token` (`grantType` `phone` or `email` with the flow's
id).

`POST /oauth/refresh` `{"refreshToken"}` → the same four fields. Kodama
stores the refresh token it gets back each time.

## Orders

1. `GET /v1/customers/orders/status?includeScheduled=true` →
   `{"orderStatus"?, "lastCanceledOrderId"?}`: the orders tab's summary.
   `orderStatus` is one of `ARRIVING`, `DELIVERING`,
   `DELIVERING_PREVIOUS_BUNDLED_ORDERS`, `CUSTOMER_PICKING_UP`,
   `PRE_DELIVERY` (under way), `CANCELED`, `DELIVERED`.
2. `GET /v3/customer/orders-list?limit=5&offset=0` → `{"orders": [{"orderId", "orderUrn", "content": {"title", "body"}, …}], "pagination"}`,
   newest first, finished ones included.
3. `GET /v1/customer/orders/tracking/init?orderIds=<id,id…>` →
   `{"orders": [{"orderId", "countryCode", "globalEntityId"}]}`.
4. `GET https://<countryCode lower>.usehurrier.com/api/tui/v1/tracking/orders/<orderId>`
   with `Authorization`, `Global-Entity-Id`, `Accept-Language`,
   `TUI-App-Platform: Android`, `TUI-App-Version`, `TUI-Sdk-Version: 3.6.0`,
   `TUI-Request-Id`, `TUI-Timezone` →

```text
{"data": {"order": {"status", "vertical", "vendor"?, "delivery"?},
          "components": {"orderStatus": {"etaTitle", "progressBar", "content": {"statusText", "subStatusText"?}, …},
                         "map": {"riders": […], …}},
          "configuration": {"pollingIntervalInSeconds", "staleDataThresholdInSeconds", "pollingEnabled"},
          "updateTimestampMs"},
 "metadata": {…}}
```

`order.status`: `CONFIRMED`, `PENDING_ACCEPTANCE`, `STARTING`, `PREPARING`,
`FINISHING`, `READY`, `ON_THE_WAY`, `ARRIVING_SOON`, `DELIVERED`.
Cancellation is not among them: a cancelled order leaves the active list and
`lastCanceledOrderId` names it. `statusText` is Glovo's own wording in the
requested language. The progress bar is a list of segments
`{"progress": 0..1, "widthWeight", "isOngoing"}`.

The app polls the tracking at `pollingIntervalInSeconds`. Kodama asks for the
summary every two minutes; while an order is under way it follows it through
the tracking service at that pace, kept between 10 s and a minute, with one
notification per order updated in place.

## Push

The app's own pushes come only through Firebase (an `ORDER` handler keyed on
`urnOrder` / `statusOrder`, live updates, courier and support chat) and Braze
over Firebase. There is no socket.
