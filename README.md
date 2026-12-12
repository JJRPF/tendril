# tendril
Local, cloud-free Android app to set up and control Belkin Wemo plugs: Wi-Fi setup over the plug's own network, no computer, no Belkin account.

Belkin has ended Wemo cloud support. Tendril talks only to the plugs, on your own network.

## What it does (v1)
- **Set up** a new or factory-reset plug: Tendril joins the plug's setup network (`Wemo.Mini.XXX` and similar), lists the Wi-Fi networks the plug can see, and sends your network and its password, encrypted for that plug.
- **Control** plugs on the home network: find them (UPnP/SSDP), switch them on and off, rename them, and reset them (clear the name and rules, clear Wi-Fi, or factory reset).

Schedules, rules, energy monitoring (Insight) and dimmers are for later.

Needs Android 10 or later. To list nearby plugs, Tendril asks for the nearby Wi-Fi devices permission (Android 13 and later) or the location permission (older versions); it never reads your location. Without that permission it can still ask Android to find the plug.

## Layout
- `wemo/`: the Wemo protocol in plain Kotlin with no Android dependencies, tested on the JVM: SOAP calls, `setup.xml` parsing, the plug's network list, the password encryption, the setup sequence, SSDP discovery.
- `app/`: the Android app (Kotlin, Jetpack Compose).

## Building
JDK 17 and the Android SDK (platform 35). Point Gradle at the SDK with `ANDROID_HOME` or a `local.properties` with `sdk.dir=...` (gitignored).

```sh
./gradlew :wemo:test test lint assembleRelease
```

The release APK is `app/build/outputs/apk/release/tendril-<version>.apk`. It is signed when a gitignored `keystore.properties` in the repo root names a keystore:

```properties
storeFile=/path/outside/the/repo/tendril-release.jks
storePassword=...
keyAlias=tendril
keyPassword=...
```

Without it the release build is unsigned. Never commit the keystore or its passwords.

On an arm64 Linux machine, the Android Gradle plugin's `aapt2` is an x86_64 binary: it needs an x86_64 emulation layer (such as qemu-user with an x86_64 C library), or an arm64 build of aapt2 passed with `-Pandroid.aapt2FromMavenOverride=<path>`.

## Credits
The protocol is ported from [pywemo](https://github.com/pywemo/pywemo) (MIT), in particular `pywemo/ouimeaux_device/__init__.py` (`setup`, `encrypt_aes128`) and `pywemo/ouimeaux_device/api/wifi_setup.py` (`encrypt_password`). pywemo's setup code comes from Vadim Kantorov's [wemosetup](https://github.com/vadimkantorov/wemosetup). The `:wemo` tests use pywemo's known-answer tests and its recorded device traffic as fixtures (`wemo/src/test/resources/pywemo-vcr`, with pywemo's license).

Wemo and Belkin are trademarks of Belkin International. Tendril is not affiliated with Belkin.
