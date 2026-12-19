# AutoOS

A light car launcher for an Android TV box (made for an EON box on an Audi RNS-E screen, 800×480). It shows the live CarPlay map and OBD data, and controls Wi-Fi, Bluetooth and the hotspot. CarPlay comes from [DiPlay](https://github.com/shihabal3amri/DiPlay), a separate app installed next to it.

The launcher's own interface is in Bulgarian.

## Install with Claude

You need a computer with [Claude Code](https://claude.com/claude-code), the box switched on and on the same Wi-Fi network, and an iPhone.

1. On the box: Settings → Device info → press "Build" 7 times. Then Developer options → turn on "Debugging" (USB and/or over the network).
2. Find the box's IP address in Settings → Network.
3. Open Claude Code in an empty folder and paste this, with your own IP address:

```text
Install AutoOS and DiPlay on my Android box and set them up for the smoothest CarPlay.
Repo: https://github.com/Denis-Dinkov/AutoOS
Box IP: 192.168.X.X
Clone the repo, read CLAUDE.md and follow its steps. Ask me before you change a system setting.
```

4. When "Allow debugging?" appears on the screen, confirm it. Only you can do that.

## What matters most for smooth CarPlay

- **Before you drive off:** Връзки (Connections) → „Изключи Wi-Fi за колата“ (Turn Wi-Fi off for the car). With no known network nearby the box keeps searching, and that takes CarPlay from about 55 down to 10–37 frames per second. The hotspot stays on.
- If DiPlay shows "Car hotspot is off", wait 20 seconds and press "Retry connection".
- In DiPlay: HEVC, Smooth video and Direct video output on, Resolution 100%, Frame rate 60 fps. The settings survive a restart.
- The Waze map comes from the phone at about 30 frames per second. The box cannot raise that.

## Limits

- Tested on one EON box with Android 12 and DiPlay 0.2.22. On another box the hotspot or the map may not work.
- OBD works with a Bluetooth ELM327. The values are chosen for an Audi A4 B7 2.0 TDI and have not been checked with a real adapter in a car yet.
- The system settings it changes can be put back: see "Undo" in [CLAUDE.md](CLAUDE.md).

## License

[GPL-3.0](LICENSE). This project is not affiliated with Audi, Apple, EON or DiPlay. Names and logos belong to their owners.
