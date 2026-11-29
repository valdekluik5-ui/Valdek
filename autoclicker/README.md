# Fast Clicker (Android)

An auto clicker for Android 7.0+. No root and no "draw over other apps" permission: it taps through an
accessibility service, and its floating controls use the accessibility overlay.

- Numbered targets you drag onto the screen (up to 10, tapped in order)
- Interval down to 0 ms, tap length, stop after N taps or N minutes, optional random offset
- Fast: each gesture carries up to 20 taps, so the per-gesture overhead is paid once per 20 taps

## Get the APK

Every push that changes `autoclicker/` builds the APK and keeps it as a private artifact named "FastClicker" on
the run's page in the Actions tab. Starting the workflow by hand also publishes a public release "Fast Clicker 1.0.N" with
`FastClicker.apk` attached.

## Build locally

    ANDROID_HOME=<sdk> KEYSTORE=fastclicker.p12 KEYPASS=<password> ./build.sh

Without `KEYSTORE` a throwaway key is used, so each build has to be installed fresh (uninstall the old one first).
To keep updates installable, add repository secrets `FASTCLICKER_KEYSTORE` (the .p12, base64) and
`FASTCLICKER_KEYPASS`; the key alias must be `fastclicker`.
