# Dodo Pizza: the mobile API Kodama uses

Read from the Android app `ru.dodopizza.app` 26.24.1 (API version 3.79.0)
and checked against the live service on 2026-12-21.

## Hosts

`https://mapi.dodois.io`, `https://mapi.dodois.com` and `https://mapi.dodois.ru`.
`GET /api/v1/countries?languageCode=ru-RU` on any of them lists the countries
with their numeric `code` (Montenegro 499), `baseUrl`, `phone.code` and
`phone.mask`; every later call goes to the country's `baseUrl`.

Azure Front Door sits in front and refuses the sign-in calls from VPN and
hosting addresses with an HTML 403 (`x-azure-ref` header, "The request is
blocked."). Authorised `GET`s from the same addresses reach Dodo. Sign-in
therefore has to leave from a residential or mobile address.

## Headers on every call

| Header | Value |
|---|---|
| `Authorization` | `Bearer <token>` once signed in |
| `CountryCode` | the country's numeric code |
| `LocalityId` | empty |
| `LanguageCode` | BCP-47, e.g. `en-US` |
| `Client` | `Android` |
| `ApiVersion` | `3.79.0` |
| `ClientVersion` | `26.24.1` |
| `DeviceId` | a random UUID, kept per account |
| `WorkflowId`, `AntifraudSessionId` | empty |
| `X-Correlation-ID` | a new UUID per call |

No request signing and no certificate pinning.

## Sign-in

1. `POST /api/v3/login/sendPinCode`, header `SessionId:` (empty), body
   `{"phoneNumber": "+382…"}`: 2xx with an empty body sends the SMS. 422: no
   SMS for this country; 429: `Retry-After` seconds.
2. `POST /api/v1/login/authorize`, body
   `{"Phone", "Password": "<SMS code>", "Country": "<numeric code>", "AppsFlyerId": ""}`,
   answers `{"token", "isNew", "client": {…}}`.

There is no refresh token: a 401 later means signing in again.

## Captcha

Any call can answer 418 with
`{"verificationKey": "<site key>", "verificationProvider": 1 | 2, "mode": 0 | 1 | 2}`.
Provider 1 is hCaptcha, 2 Yandex SmartCaptcha. The app solves it in a WebView
and repeats the call with `VerificationToken: <token>` and
`VerificationKey: <verificationKey>`, five rounds at most.

- hCaptcha: `https://js.hcaptcha.com/1/api.js` with `host=<site key>.android-sdk.hcaptcha.com`,
  as hCaptcha's Android SDK does; without a host it answers `invalid-data`.
- Yandex: `https://smartcaptcha.cloud.yandex.ru/captcha.js` on a page whose base
  URL is `https://dodopizza.ru` (the app's `assets/captcha.html`).

Kodama asks by a notification on the "Captchas to solve" channel and
retries once the person has solved it.

## Orders

`GET /api/v2/order` → `{"orders": [ … ], "cancellationReasons": [ … ]}`. Per order:
`orderUUId`, `orderNumber`, `orderType` (1 delivery),
`orderStateInfo {state, totalBars, finishedBars}`,
`widget {title, subtitle, body}` (the app's own wording of the state),
`estimatedDeliveryArrivalTimeUtc`, `canBeCancelled`, `address`, …

| state | meaning |
|---|---|
| 1 | accepted |
| 2, 3, 4 | scheduled (delivery, takeaway) |
| 5 | cooking |
| 6 | packing |
| 7 | ready for takeaway |
| 8 | on the way |
| 9 | completed |
| 10 | cancelled |
| 11 | courier arriving |

The app polls every 15 s on its tracking screen. Its Google push carries the
same fields (`orderId`, `orderState`, `finishedProgressBars`,
`totalProgressBars`, `title`, `subtitle`, `message`). Kodama polls every
15 s while an order is under way, every minute for a scheduled one and every
two minutes otherwise, and keeps one notification per order, updated in place.

The courier's position is at `GET /api/v1/order/courierlocation?orderId=`;
Kodama does not use it.
