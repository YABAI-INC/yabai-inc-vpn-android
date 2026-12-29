# YABAI-NET VPN for Android

See the internet as it looks in another country. A free and simple app that finds working servers for you, mostly from the
volunteers of [VPN Gate](https://www.vpngate.net/). No account, nothing to pay, no advertising. It is the simple view of
[YABAI-NET VPN](https://github.com/YABAI-INC/yabai-inc-vpn) for Windows, Linux and Mac, on a phone.

<p align="center">
  <img src="docs/images/choose.png" width="32%" alt="The main screen: choose a country, and its best servers are listed with their speed and the streaming services they work with">
  <img src="docs/images/connected.png" width="32%" alt="Connected: the country and address websites see, time and data used, and buttons that open the streaming services">
</p>

1. **Choose a country.** Its servers are tested in 10 to 40 seconds.
2. **Pick a server**, or press **Choose for me**. The best come first, and there are more as you scroll down. You see each
   server's real speed and whether Netflix, Disney+ and Prime Video accept it.

If a server disappears or you leave the Wi-Fi, the app connects again by itself. It needs Android 8 or newer, and speaks
English, Español, Français, Deutsch, Português (Brasil), 日本語, 한국어, 简体中文 and 繁體中文.

The gear opens the settings: language, light or dark, updates, and Netflix.

When there is a new version, the main screen says so while you are not connected, and links to its page on GitHub. Download
the file there and open it to install it.

## Netflix

Netflix refuses many VPN servers only after you sign in, so a test without an account cannot tell. These servers have a
**?**. A **✓** means that a signed-in member has seen everything there in the last 24 hours. Users of this app and of the
desktop app share these results; only the servers' addresses are sent, and you can turn it off.

To check more servers, press **Increase test accuracy** and sign in on Netflix's own page. In each test, the app then checks
up to 5 of the best servers with your account, one after another. You can choose 1 to 15. The session is encrypted on your
phone until you sign out. Netflix's terms do not allow automated access and it may put an account on hold, so a low number
is safer.

To stop these checks for a while, turn off *Check servers with your Netflix account* in the settings. You stay signed in.

Netflix refuses different servers to different profiles. The **Netflix profile** button changes the profile without signing in
again. With **Profile cycling**, you tick several: if Netflix refuses one on a server, the app tries the next, and the server
counts as working when one does. Tap the marks below a server to see which profiles work there. Each profile means more
questions from your account, so tick only those you use. Profiles locked with a PIN cannot be used.

> **Volunteers run these servers.** They can see which sites you visit, and many keep logs. Do not use them for banking
> or anything private, and follow the law where you live.

## So that nothing leaks

While connected, everything goes through the VPN, and IPv6 is blocked. If the connection is lost for good, your phone goes
back to its normal connection. To prevent that too, open Android's *Settings → Network & internet → VPN*, press the gear
beside YABAI-NET VPN, and turn on **Always-on VPN** and **Block connections without VPN**.

## Build it

With JDK 21 and the Android SDK:

```
./gradlew :app:assembleRelease
./gradlew :core:test :app:testDebugUnitTest
```

- `core` has no Android in it: the VPN client, the server lists, the tests of servers and services, and all decisions.
  `./gradlew :core:test -Plive` also tries real servers.
- `app` is the screen and Android's side of the VPN.
- `tools` makes the icon and the translations, and has an OpenVPN server for a test.

Without a signing key of your own (`RELEASE_KEYSTORE`, `RELEASE_ALIAS`, `RELEASE_PASSWORD`), the app is signed with the
key for trials, and cannot be published. On Windows, `tools/release.ps1` asks for the key's password and builds a signed app.

[MIT License](LICENSE). The font is [Inter](https://rsms.me/inter/), under the SIL Open Font License. This is not a product
of VPN Gate, OpenVPN or any streaming service.
