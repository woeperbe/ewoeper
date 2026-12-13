# Woeper eClock (Android viewer for the eClock32) (Android, Kotlin + Jetpack Compose)

<img src="docs/app.png" alt="The app showing a clock (drawn illustration, not a screenshot)" width="30%">

Shows an eClock32 live: the 32 x 8 LED display, the current readings, the 24 hour chart, today / all-time ranges and, on a clock with the P1 meter, the month peak page. Same features as the iOS version (EClockIOS).

## Open and run
1. Android Studio: File > Open > this folder. Let Gradle sync (it downloads Gradle 8.9 and the libraries).
2. Run on a phone on the same Wi-Fi as the clock (USB debugging) or on an emulator that can reach your LAN.
3. The first screen lists clocks found through mDNS. Tap one, or type its address.

## What it calls on the clock (all plain HTTP)
| Address | Used for |
|---|---|
| `http://IP:81/` | Live display, server-sent events. Each `data:` line is `{"w":32,"r":[8 hex strings]}`. A `: ping` comment comes every 15 s. Needs eClock32 firmware with the stream (InfoPages.h `StreamPump`). |
| `http://IP/hist` | `{"s":300,"e":<local time of the newest slot, s>,"t":[288 tenths],"h":[288 tenths]}`, oldest first, null = no value. Every 60 s. |
| `http://IP/json` | Name, current and min / max temperature (as text). Every 15 s. |

## Same as the iOS version
- **Several clocks:** tap the clock's name in the top bar for a menu with your clocks and the ones found on the network, or swipe the LED display left / right to go to the next / previous clock. Every clock you use is remembered; in Settings you can add one by IP address and remove clocks with the bin.
- **Demo eClock:** built in, needs no hardware or network (pick it in Settings or in the menu).
- **eSensor32 and eSensorDual32:** the app finds out by itself what a device is (clock, sensor, dual sensor). Sensors show the 7-segment displays, the 24 hour chart, the times of minimum and maximum.
- **Device settings:** the slider button in the top bar opens the device's own setup page (`/config`) as native screens. Changed fields are saved to `/setup` on the device itself, with a save bar, discard, restart and "Get it now" buttons.
- **Show demo clock:** switch in Settings to hide the demo from the lists.
- **Charts:** smoothed 24 hour curves with rounded axes and a legend.
- Uses the jsoup library to read the setup page.
- **Device status:** the (i) button in the top bar opens the device's status page (`/status`) as a native screen: the glance row (time synced, Wi-Fi quality, up time) and every group (Firmware, Flash memory, Hardware, Running, Network ...). Works for the ESP8266 eClock, eClock32, eSensor32 and eSensorDual32. "Refresh" button, and "Refresh every 5 seconds".
- **ESP8266 eClock (firmware 8.1 or later):** its device settings work too. Its `/config` is a list of sections and each section is its own page (`/config?s=...`), so opening takes a few seconds. Two-way choices show as segmented buttons.
- **Settings button:** a gear icon instead of the word.
- **Month peak:** the screen appears only when `/peakdata` shows the P1 meter is read or holds real values; otherwise the app shows only the clock and Settings hides "Show first".
- **Theme:** follows the phone's dark / light mode.
- **Background:** the app stops reading (and looking for clocks) when you leave it and resumes when you come back.
- **Numbers** always use a dot (21.5), like the clock.

## Notes
- Clear text HTTP is allowed in `res/xml/network_security_config.xml`, the clock has no HTTPS.
- The stream allows 2 viewers at once. A third gets HTTP 503; the app retries every second.
- Pixel decoding: row string = 32 bits, left pixel = highest bit.
- mDNS finds only IPv4 answers. If your clock is not listed, type its address.
- This code was written without compiling it. Send the first build error if there is one.

## Third-party libraries
Not included in this repository, downloaded by Gradle when you build: Kotlin, AndroidX and Jetpack Compose (Apache 2.0),
OkHttp (Apache 2.0) and jsoup (MIT). Each keeps its own licence.

## Licence
MIT, see [LICENSE](LICENSE).
