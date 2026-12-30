# What the app says to a server

The app uses three requests and one open connection. All bodies are JSON in UTF-8. Times are ISO 8601 in UTC. Fields a side doesn't know are ignored, so both can grow.

## Pair

The dashboard shows a short code, or a QR code that holds this link.

```
sparetext://pair?server=https%3A%2F%2Fsms.example.com&code=K7Q4M2
```

`POST /api/v1/device/pair`, without a token.

```json
{
  "code": "K7Q4M2",
  "name": "Pixel 8",
  "model": "Google Pixel 8",
  "os": "Android 16",
  "appVersion": "1.0.0",
  "platform": "android",
  "mode": "native",
  "capabilities": { "send": true, "receive": true, "deliveryReports": true }
}
```

The answer.

```json
{
  "device": { "id": "dev_1", "name": "Pixel 8" },
  "token": "a long random string",
  "wake": { "type": "ntfy", "url": "https://sms.example.com/wake/abc123" },
  "config": { "pollSeconds": 60, "sendIntervalMs": 1500, "maxBatch": 10, "receiveEnabled": true }
}
```

`wake` and `config` are optional. An error has the HTTP status and a message the app shows as it is.

```json
{ "error": { "code": "code_expired", "message": "That code has expired. Make a new one." } }
```

A code should work once and only for a few minutes.

## Sync

`POST /api/v1/device/sync` with `Authorization: Bearer <token>`. The app calls it when something happened on the phone, when the wake connection says so, and every `pollSeconds`.

```json
{
  "status": { "battery": 0.82, "charging": true, "appState": "background", "wakeConnected": true, "smsAllowed": true, "appVersion": "1.0.0", "mode": "native" },
  "results": [{ "id": "msg_1", "status": "failed", "at": "2026-12-30T10:00:00Z", "error": "RESULT_ERROR_NO_SERVICE" }],
  "received": [{ "localId": "open-1798624800000-7", "from": "+12025550123", "text": "Yes, see you at 7", "receivedAt": "2026-12-30T10:00:00Z" }],
  "want": 10
}
```

- `results` has a line each time a text becomes `sent`, `delivered` or `failed`.
- `received` has the texts the phone got. The same `localId` can come twice when an answer was lost, so keep one.
- `want` is how many new texts the phone will take now. It is 0 while the phone still has texts to send, is paused, or may not send.

Anything but a 200 counts as not received, and the app says it all again later. The answer.

```json
{
  "jobs": [{ "id": "msg_2", "to": "+12025550123", "text": "Your table is ready.", "attempt": 1, "expiresAt": "2026-12-30T10:15:00Z" }],
  "config": { "pollSeconds": 60, "sendIntervalMs": 1500, "maxBatch": 10, "receiveEnabled": true }
}
```

- `id` names a text for good. The app sends each id once. If you got no result, hand the job out again with a higher `attempt`, and the app repeats its answer. An id that failed goes out again only as `attempt` 1, for when a person pressed Retry.
- `expiresAt` is optional. A text that is late fails with `expired`.
- `401` means the phone was removed. The app forgets the server and shows the first screen.

## Wake

`GET <wake.url>/json` stays open and sends one JSON object a line, in the format [ntfy](https://ntfy.sh) uses. The app syncs when it reads an `open` or a `message` event.

```
{"event":"open"}
{"event":"keepalive"}
{"event":"message"}
```

Send a `keepalive` at least every two minutes. Never put a number or the words of a text in here. Without a wake address the app still works, by polling.

## Leave

`POST /api/v1/device/unpair` with the token, when the person taps Disconnect. The app doesn't wait for a good answer.

## Errors a text can fail with

| `error` | What happened |
|---|---|
| `RESULT_ERROR_NO_SERVICE`, `RESULT_ERROR_RADIO_OFF`, `RESULT_ERROR_GENERIC_FAILURE` and other `RESULT_ERROR_` names | Android's own reason |
| `DELIVERY_FAILED: TP-Status 0x..` | The carrier's report says it didn't arrive |
| `PERMISSION_DENIED` | The app may not send texts |
| `RESULT_INVALID_ARGUMENTS` | The number or the text is empty |
| `SIM_NOT_AVAILABLE` | The job asked for a certain SIM. This app sends only from the default one |
| `expired` | It was past `expiresAt` |
