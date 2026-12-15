# Priberry TV OS

A calm home screen for Android TV. It starts quickly, stays out of the way, and runs well on cheap TVs with 1 GB of memory.

- **Home:** a large clock, a greeting, the weather, and the apps you choose. Nothing else: no ads, no rows of shows somebody wants you to watch.
- **Moods:** one press changes the look of the room. Daylight, Cinema, Cosy, Aurora, Berry, or a photo frame of your own pictures.
- **Phone remote:** open a page on your phone (scan the code in Customise). It works as a touchpad, a keyboard for any search box, media keys, volume, and a way to send photos and videos to the TV. It only works on your home Wi-Fi, and only with the code shown on the TV.
- **Control panel:** hold Menu on the TV remote for the time, brightness, volume, the sleep timer and the mood, over any app.
- **Speed up:** turns off apps that slow the TV down. It never uninstalls anything, and one press on “Turn everything back on” undoes all of it.
- **Screensaver:** slow colour drifting over black with the time and weather, the clock alone, or your photos.

## Install

You need a computer with [adb](https://developer.android.com/tools/adb) and the TV on the same Wi-Fi.

1. On the TV, turn on **Developer options**: Settings › Device Preferences › About, then press OK on **Build** seven times.
2. In Developer options, turn on **USB debugging** (on some TVs it is called **Network debugging**).
3. On the computer:

   ```bash
   adb connect <the TV's IP address>:5555
   adb install priberry-tvos.apk
   ```

4. Press Home on the remote and choose **Priberry TV OS**. Then open Customise to set your name, town and apps.

The control panel, the phone touchpad and Speed up each ask once for the permission they need, and explain why.

## Build

```bash
./gradlew assembleOpenRelease
```

The APK is written to `app/build/outputs/apk/open/release/`. It needs JDK 17 and the Android SDK (platform 34).

**An edition of your own:** create `app/src/mine/` with your own `Covers.kt` (copy it from `app/src/open/`) and any artwork, then put your defaults in `local.properties` (`home.name`, `weather.place`, `weather.lat`, `weather.lon`, `mine.applicationId`). Both are git-ignored. Build it with `./gradlew assembleMineRelease`.

**Signing:** release builds are signed with the Android debug key for now. Before you hand an APK to other people, make your own release key and sign with that.

## Tested on

A Xiaomi Mi TV (Android 9, 1 GB of memory, 720p). It should run on Android 9 and later, but other TVs haven't been tested yet. If it misbehaves on yours, please open an issue and include the TV model and Android version.

## Privacy

Nothing leaves your home except the weather request. See [PRIVACY.md](PRIVACY.md).

## Licence

MIT, see [LICENSE](LICENSE). The font and icons are other people's work under their own open licences: see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
