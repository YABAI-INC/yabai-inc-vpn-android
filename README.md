# YABAI-INC VPN for Android

See the internet as it looks in another country. A free and simple app that finds working servers for you, mostly from the
volunteers of [VPN Gate](https://www.vpngate.net/). No account, nothing to pay, no advertising. It is the simple view of
[YABAI-INC VPN](https://github.com/YABAI-INC/yabai-inc-vpn) for Windows, Linux and Mac, on a phone.

<p align="center">
  <img src="docs/images/choose.png" width="32%" alt="The main screen: choose a country, and the three best servers are offered with their speed and the streaming services they work with">
  <img src="docs/images/connected.png" width="32%" alt="Connected: the country and address websites see, time and data used, and buttons that open the streaming services">
</p>

1. **Choose a country.** Its servers are tested in about 10 seconds.
2. **Pick one of the three best**, or press **Choose for me**. You see each server's real speed and whether Netflix, Disney+
   and Prime Video accept it.

If a server disappears or you leave the Wi-Fi, the app connects again by itself. It needs Android 8 or newer, and speaks
English, Español, Français, Deutsch, Português (Brasil), 日本語, 한국어, 简体中文 and 繁體中文.

> **Volunteers run these servers.** They can see which sites you visit, and many keep logs. Do not use them for banking
> or anything private, and follow the law where you live.

## So that nothing leaks

While connected, everything goes through the VPN, and IPv6 is blocked. If the connection is lost for good, your phone goes
back to its normal connection. To prevent that too, open Android's *Settings → Network & internet → VPN*, press the gear
beside YABAI-INC VPN, and turn on **Always-on VPN** and **Block connections without VPN**.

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
key for trials, and cannot be published.

[MIT License](LICENSE). The font is [Inter](https://rsms.me/inter/), under the SIL Open Font License. This is not a product
of VPN Gate, OpenVPN or any streaming service.
