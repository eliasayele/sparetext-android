# Contributing

Thanks for looking. This app does one job, sending and receiving SMS for a server, and stays small on purpose.

**What fits.** Bug fixes, phones or carriers where it misbehaves, accessibility, translations, and tests.

**What doesn't.** Campaigns, contact lists, message templates, analytics, or anything that needs Google Play services. Please open an issue before you build something large.

Before a pull request, run this and try the change on a real phone or the emulator.

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Use made-up numbers in tests and screenshots, such as +1 202 555 0123.

By sending a change you agree that it is licensed under GPL-3.0, and that Sparetext may also use it in its other apps.
