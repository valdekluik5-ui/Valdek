# Fast Clicker (Android)

An auto clicker for Android 7.0+, no root. It taps through [Shizuku](https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api)
(free on the Play Store, started over Wireless debugging) instead of an accessibility service, because Android's
fraud protection blocks sideloaded apps that ask for Accessibility. The floating controls need "display over other apps".

- Numbered targets you drag onto the screen (up to 10, tapped in order)
- Interval down to 0 ms, tap length, stop after N taps or N minutes, optional random offset
- Fast: the tap loop runs inside Shizuku's shell-privileged process and injects touch events directly
  (`TapService`), with no per-tap command or round trip to the app

## Get the APK

Every push that changes `autoclicker/` builds the APK and keeps it as a private artifact named "FastClicker" on
the run's page in the Actions tab. Starting the workflow by hand also publishes a public release "Fast Clicker 1.0.N" with
`FastClicker.apk` attached.

## Build locally

    ANDROID_HOME=<sdk> KEYSTORE=fastclicker.p12 KEYPASS=<password> ./build.sh

Without `KEYSTORE` a throwaway key is used, so each build has to be installed fresh (uninstall the old one first).
To keep updates installable, add repository secrets `FASTCLICKER_KEYSTORE` (the .p12, base64) and
`FASTCLICKER_KEYPASS`; the key alias must be `fastclicker`.
