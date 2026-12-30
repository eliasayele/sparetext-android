# Sparetext Gateway, an open source Android SMS gateway

Turn an Android phone into an SMS gateway. Your code asks for a text over a REST API, this app sends it from the phone's own SIM, and every text the phone receives goes back to your code.

This is the Android app that sends and receives for [Sparetext](https://sparetext.dev), written small enough to read in one sitting. It is about 1,300 lines of Kotlin, with no analytics, no ads and no Google services.

<p>
  <img src="docs/images/home-light.png" width="240" alt="The app connected, with the switch on and a list of texts it sent and received">
  <img src="docs/images/connect-light.png" width="240" alt="Connecting the phone with a code from the dashboard">
  <img src="docs/images/home-dark.png" width="240" alt="The same screen in dark mode">
</p>

[What it does](#what-it-does) · [Start](#start) · [Send a text](#send-a-text) · [Your own server](#use-your-own-server) · [How it works](#how-it-works) · [textbee, httpSMS and SMSGate compared](#compared-with-textbee-httpsms-and-smsgate) · [Questions](#questions-people-ask)

## What it does

- **Sends SMS from your own number.** A long text leaves as a concatenated SMS and counts as sent only when every part has left.
- **Reports what happened.** `sent`, `delivered` from the carrier's delivery report, or `failed` with Android's reason, such as `RESULT_ERROR_NO_SERVICE`.
- **Receives SMS** and hands each one to the server, also when the phone was offline when it came in.
- **Never sends a text twice.** If the server repeats a text because an answer got lost, the app reports the result again and sends nothing.
- **Starts by itself** after a restart, and keeps an open connection, so a text leaves within seconds.
- **Keeps to Android's pace.** Android lets an app send about 30 parts a minute, and the app spaces texts to stay under that.

## What it leaves out

The [app on sparetext.dev](https://sparetext.dev/download) is a different, larger app and its source isn't here. This table says which one you want.

| | Sparetext Gateway (this repository) | The Sparetext app |
|---|---|---|
| Send and receive SMS | Yes | Yes |
| Delivery reports | Yes | Yes |
| Choose the SIM for each text | No, the phone's default SIM | Yes |
| Pictures (MMS) | No | Yes |
| Holds texts until service is back | No, it reports the failure | Yes |
| Read and answer conversations in the app | No | Yes |
| Source code | Here, GPL-3.0 | Closed |

The Sparetext service (the API, dashboard, webhooks and [MCP server](https://github.com/eliasayele/sparetext-mcp)), the iPhone app and the Mac app aren't open source either.

## Start

You need an Android phone with a SIM, on Android 8 or newer.

1. Get the APK from [Releases](https://github.com/eliasayele/sparetext-android/releases), or build it.

   ```bash
   git clone https://github.com/eliasayele/sparetext-android
   cd sparetext-android
   ./gradlew :app:installDebug
   ```

   Building needs JDK 21 and the Android SDK.

2. Make a free account at [sparetext.dev/signup](https://sparetext.dev/signup). Free covers 1 phone and 300 texts a month, with no card.
3. In the dashboard, choose **Add phone**. Scan the QR code with the phone's camera, or type the code into the app, and tap **Connect**.
4. Allow texts, and allow the app to keep running while the phone sleeps.

Install only one of the two apps on a phone. With both, each text the phone receives arrives twice.

## Send a text

Make a key on the [API keys page](https://sparetext.dev/keys).

```bash
curl -X POST https://sparetext.dev/api/v1/messages \
  -H "x-api-key: $SPARETEXT_API_KEY" -H "content-type: application/json" \
  -d '{"to": "+12025550123", "text": "Your table is ready."}'
```

Received texts come to your code by [signed webhook](https://sparetext.dev/docs) or by polling, and to AI agents through the [MCP server](https://github.com/eliasayele/sparetext-mcp). Examples in curl, Python, Node.js, PHP, Go, Ruby and Java are in [sparetext-examples](https://github.com/eliasayele/sparetext-examples).

A new phone passes on texts only from people you have texted first. You can change that in the phone's menu under **Phones** on the dashboard.

## Use your own server

The app isn't tied to sparetext.dev. Type another address in the **Server** field and it talks to that one. The server has to answer two requests, `pair` and `sync`, which [docs/protocol.md](docs/protocol.md) describes with examples. No server code is included here.

## How it works

| File | What's in it |
|---|---|
| [`Gateway.kt`](app/src/main/kotlin/dev/sparetext/gateway/Gateway.kt) | The loop that reports results, hands over received texts and takes new ones to send |
| [`Sms.kt`](app/src/main/kotlin/dev/sparetext/gateway/Sms.kt) | `SmsManager`, one result per part, and the carrier's status codes |
| [`Receivers.kt`](app/src/main/kotlin/dev/sparetext/gateway/Receivers.kt) | Incoming texts, the radio's answers, start after a restart |
| [`GatewayService.kt`](app/src/main/kotlin/dev/sparetext/gateway/GatewayService.kt) | The foreground service, the open connection, the once-a-minute check |
| [`Store.kt`](app/src/main/kotlin/dev/sparetext/gateway/Store.kt) | SQLite for results and received texts, and the sealed token |
| [`Api.kt`](app/src/main/kotlin/dev/sparetext/gateway/Api.kt), [`Protocol.kt`](app/src/main/kotlin/dev/sparetext/gateway/Protocol.kt) | The requests and what they carry |
| [`MainActivity.kt`](app/src/main/kotlin/dev/sparetext/gateway/MainActivity.kt) | The two screens, in Jetpack Compose |

Run the tests with `./gradlew :app:testDebugUnitTest`.

## Privacy

- The app talks to one server, the one you connect it to. There is no analytics and no crash reporting.
- The words of a text you send are never saved by the app. A received text is saved until the server has it, then its words are deleted from the app.
- The token that lets the phone in is encrypted with a key from the Android Keystore and left out of backups.
- Release builds refuse plain `http`.

It asks for SMS (to send and receive), notifications (Android wants one while the app runs in the background) and the battery exception (so a text isn't held back while the phone sleeps). It never reads your old texts or your contacts.

## Compared with textbee, httpSMS and SMSGate

They are good projects and all three also publish their server code, which this repository doesn't. Read from their own pages in December 2026.

| | Sparetext Gateway | [textbee](https://github.com/textbee/textbee) | [httpSMS](https://github.com/NdoleStudio/httpsms) | [SMSGate](https://github.com/capcom6/android-sms-gateway) |
|---|---|---|---|---|
| Android app | GPL-3.0 | AGPL-3.0 | AGPL-3.0 | Apache-2.0 |
| Server code | Closed, protocol documented | Open, AGPL-3.0 | Open, AGPL-3.0 | Open, Apache-2.0, or on the phone itself |
| Free hosted plan | 1 phone, 300 texts a month | 1 phone, 300 a month, 50 a day | 200 texts a month | Free cloud server |
| iPhone too | Yes, with Sparetext's own apps | No | No | No |
| MCP server for AI agents | Yes, hosted | Yes, hosted or local | No | No, a skill file |
| Oldest Android | 8 | 7 | 9 | 5 |

- **Pick textbee or httpSMS** when you want to run the whole service yourself, server included.
- **Pick SMSGate** when you want the API on the phone itself, with nothing in between.
- **Pick Sparetext** when you want a hosted API and MCP server that work today, an app you can read, and an iPhone in the mix.

More in [Android SMS gateway apps compared](https://sparetext.dev/blog/android-sms-gateway-apps-compared).

## Questions people ask

**Is Sparetext open source?**
The Android app that sends and receives is, in this repository, under GPL-3.0. The Sparetext service, the larger Android app, the iPhone app and the Mac app are closed.

**Is it on Google Play or F-Droid?**
No. Google Play allows the SMS permissions mostly for a phone's default texting app. Install the APK or build it.

**Can I send marketing texts with it?**
It isn't made for that. Carriers filter bulk texts from personal numbers. Use it for reminders, alerts, codes and conversations with people who know your number.

**Does it work with RCS?**
No. It sends and receives SMS. If the phone uses RCS chats, some replies stay in Google Messages. Turn RCS chats off on a phone whose replies you need.

## Contributing

Bug reports and small pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) says what fits. Please report security problems privately, as [SECURITY.md](SECURITY.md) says.

## Licence

[GPL-3.0](LICENSE). You may use, study, change and share it, and an app you build from it and give to others has to be open under the same licence.

The Sparetext name and logo aren't part of that licence. If you publish a changed version, give it your own name, icon and application id.
