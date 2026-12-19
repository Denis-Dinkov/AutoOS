# AutoOS: install guide for Claude

You are helping someone install this car launcher and DiPlay (wireless CarPlay) on their own Android TV box over adb.
Reply in the person's language. They may not be technical.

## Rules

- Work only on the box whose address the person gave you. Run `adb devices` and pass `-s <ip>:5555` on every command.
- Before each step marked **ASK**, say in plain words what it changes and how to undo it, then wait for a yes.
- Do not disable or uninstall the box's own apps, and do not root it.
- The person confirms the adb dialog, pairs the iPhone and types every password themself.
- Check each step's result before the next. If a step fails, show the error and stop; do not force it.
- adb over Wi-Fi drops when the box's Wi-Fi drops. Reconnect with `adb connect`; after a drop, do not trust an old screenshot.

## 1. Connect and check

```bash
adb connect <ip>:5555
adb -s <ip>:5555 shell 'getprop ro.product.model; getprop ro.build.version.sdk; dumpsys media.player | grep -i "hevc.*decoder"; cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1'
```

- AutoOS needs SDK 28 or newer; the live map needs SDK 30 or newer. Tested only on SDK 31.
- Write down the current Home app from the last line: it is needed to undo step 3.
- A hardware HEVC decoder has a vendor name (`OMX.amlogic.hevc…`, `c2.<vendor>…`). `OMX.google.*` and `c2.android.*` are software.

## 2. Install both apps

Tell the person the sources and sizes (AutoOS about 0.15 MB, DiPlay about 19 MB) and get a yes before downloading.

```bash
gh release download --repo Denis-Dinkov/AutoOS --pattern AutoOS.apk
gh release download v0.2.22 --repo shihabal3amri/DiPlay --pattern 'DiPlay-*.apk' --pattern SHA256SUMS.txt
shasum -a 256 -c SHA256SUMS.txt --ignore-missing
adb -s <ip>:5555 install -r AutoOS.apk
adb -s <ip>:5555 install -r DiPlay-0.2.22.apk
```

Without `gh`, download from the two repositories' Releases pages. Stop if the DiPlay checksum does not match.
0.2.22 is the tested DiPlay version; its screens may differ in a newer one.

## 3. Set up AutoOS

**ASK** for this group: AutoOS becomes the Home screen and gets its own permissions.

```bash
adb -s <ip>:5555 shell pm grant bg.autoos android.permission.ACCESS_FINE_LOCATION
adb -s <ip>:5555 shell appops set bg.autoos WRITE_SETTINGS allow
adb -s <ip>:5555 shell appops set bg.autoos SYSTEM_ALERT_WINDOW allow
adb -s <ip>:5555 shell appwidget grantbind --package bg.autoos --user 0
adb -s <ip>:5555 shell cmd package set-home-activity bg.autoos/.HomeActivity
```

Location is for the Wi-Fi and Bluetooth lists, `WRITE_SETTINGS` for the hotspot switch, `SYSTEM_ALERT_WINDOW` for night dimming.

**ASK** separately: the hotspot button uses an Android API that is hidden from apps. This opens that one class to every app on the box.
Read the old value first. If it is not `null` or empty, stop and discuss it, because this overwrites it.

```bash
adb -s <ip>:5555 shell settings get global hidden_api_blacklist_exemptions
adb -s <ip>:5555 shell "settings put global hidden_api_blacklist_exemptions 'Landroid/net/TetheringManager;'"
```

**ASK** separately, only if `settings get secure location_mode` prints 0 (the Wi-Fi list stays empty without it):

```bash
adb -s <ip>:5555 shell settings put secure location_mode 3
```

Then force-stop AutoOS once (`am force-stop bg.autoos`) and press Home (`input keyevent HOME`).
Check: AutoOS is in front, and the hotspot comes up (`dumpsys wifi | grep SoftApInfo` shows a frequency). Above 5000 is 5 GHz, which CarPlay needs to be smooth.

## 4. Set up DiPlay

Open DiPlay on the box. The person grants its permissions and follows its connection setup with the box's built-in hotspot.
Then in DiPlay → Settings (the search field finds each one):

| Setting | Value | Why |
|---|---|---|
| Efficient video (HEVC) | On, only with a hardware decoder | sharper picture for the same data |
| Resolution | 100% | 67% is lighter if the box cannot keep up |
| Frame rate | 60 fps | |
| Smooth video (experimental) | On | shows frames at the iPhone's own rhythm; costs about 60 ms of touch delay |
| Direct video output (experimental) | On | the decoder's picture goes straight to the display hardware; decoding fell from about 15 to 5 ms |
| Share the live map with other launchers | On | the map on AutoOS's home screen |
| CarPlay map on instrument cluster | On | the stream that map uses |
| Open after the car starts | as the person likes | DiPlay then opens over AutoOS after boot |
| Car button in CarPlay | optional | "Choose image" offers the bundled Audi icon; the button returns to AutoOS |

Choose "Reconnect now" afterwards.
With the two experimental options, screenshots of CarPlay can come out blank although the screen is fine. Ask the person to look, and turn both off if their screen is blank too.
All of these settings survive a restart of the box.
Check: `logcat -d | grep "video decoder configured"` shows `video/hevc` and a vendor decoder.

## 5. Measure

With CarPlay in front, let the person scroll a list in Spotify or Music for 15 seconds, then:

```bash
adb -s <ip>:5555 shell 'logcat -d | grep DiPlay-VideoStats | grep -v stream=111 | tail -4'
```

Good is 50–60 `rx` fps while scrolling, `maxGap` under 120 ms, decode `p90` under 16–20 ms. A still screen sends few frames, so low numbers without scrolling mean nothing. Waze sends about 30 fps; the box cannot raise that.
Swiping between CarPlay's icon pages, measured on the test box from the display's own frame times: 45 fps with 26% of frames late by default, 54-58 fps with 3-7% late with Smooth video and Direct video output. It is less smooth right after connecting and in the first minute or so after the box starts.

## 6. Last: Wi-Fi off for the car

With no known network in range the box keeps scanning, and every scan takes the radio from the hotspot. Measured on the test box: about 55 fps without scans, 10–37 fps with stalls up to 1.7 s during them.

Do this last, because it **ends the adb connection over Wi-Fi**. Tell the person that first. In AutoOS: Connect → "Turn Wi-Fi off for the car". The hotspot stops and returns by itself after about 20 seconds. If DiPlay then says "Car hotspot is off", press "Retry connection". "Wi-Fi is off" on the same screen turns it back on.

Android does not let an app switch Wi-Fi while the hotspot is up, which is why AutoOS restarts the hotspot and does not do this automatically each time CarPlay opens.

## Undo

```bash
adb -s <ip>:5555 shell cmd package set-home-activity <the old Home app from step 1>
adb -s <ip>:5555 shell settings delete global hidden_api_blacklist_exemptions
adb -s <ip>:5555 uninstall bg.autoos
```

Put `location_mode` back to its old value if you changed it.

## Build from source

JDK 17 and the Android SDK (platform 35), with `sdk.dir` in `android/local.properties`:

```bash
cd android && ./gradlew testReleaseUnitTest assembleRelease
```

The release build is signed with the local debug key. An APK you build does not install over the published one: uninstall first, which clears AutoOS's settings.

## Known problems

- Map black or missing: check both map settings in step 4, then open and leave another AutoOS tab.
- Hotspot error "code 5": Wi-Fi was busy; AutoOS retries by itself.
- `am start` of AutoOS from adb can create a second copy of its screen. Use `input keyevent HOME`.
- The box restarts by itself in the car: suspect its power supply first.
