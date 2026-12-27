# LibrePods for Linux

The Qt desktop app shows AirPods battery levels in the system tray.
Switch listening modes, toggle Conversation Awareness or bind a listening
mode to a [keyboard shortcut](#listening-mode-shortcuts).

For [earbud and case updates](../android/README.md#airpods-firmware-updates),
[heart rate](../android/README.md#heart-rate), [head tracking](../android/README.md#spatial-audio)
or [hearing profile backups](../android/README.md#back-up-hearing-settings),
connect a supported pair directly to Android. See the [platform comparison](../README.md#feature-availability).

## Build and connect

Build the Qt app from source on Linux. It uses BlueZ for Bluetooth,
D-Bus for desktop integration, and the PulseAudio client library for volume
control. PipeWire users can use the PulseAudio compatibility service.

On Debian or Ubuntu, install the build tools and Qt 6 modules.

```sh
sudo apt install build-essential cmake ninja-build pkg-config libssl-dev libpulse-dev \
    qt6-base-dev qt6-declarative-dev qt6-connectivity-dev qt6-tools-dev qt6-tools-dev-tools \
    qml6-module-qtquick qml6-module-qtquick-controls qml6-module-qtqml-workerscript \
    qml6-module-qtquick-templates qml6-module-qtquick-window qml6-module-qtquick-layouts
```

Pair and connect your AirPods in the desktop Bluetooth settings. From the
repository root, build and start LibrePods in your desktop session.

```sh
cmake -S linux -B linux/build -G Ninja
cmake --build linux/build
./linux/build/librepods
```

## Desktop controls

Choose **Open** or **Settings** from the tray menu.

| Where | What you can change |
| --- | --- |
| Main window | Pick a listening mode or toggle **Conversational Awareness**. **Adaptive Noise Level** appears in Adaptive mode. **Hearing Aid** is read-only and appears when the AirPods report its state. |
| Settings → Pause Behavior When Removing AirPods | Choose **One Removed**, **Both Removed** or **Never**. With **One Removed**, you can listen with a single AirPod while the other stays in its case. |
| Settings while connected | Rename the pair or request **One Bud ANC Mode**. |
| Playback settings | Request **Personalized Volume**, **Allow Off Listening Mode** or **Sleep Detection**. |
| Stem settings | Change **Press Speed**, **Hold Duration**, **Swipe for Volume** or **Volume Swipe Duration**. |
| Settings | Choose **Auto-Start on Login**, **Enable System Notifications** and the number of **Bluetooth Retry Attempts**. |

The window and tray show the listening modes available for the connected
model. Changing modes with a stem updates both when the AirPods report
the change. On AirPods Pro 2 and 3, **Off** appears when the pair reports
that it allows Off or reports Off as the current mode without a separate
preference. An explicit restriction hides Off.

Playback and stem options appear in **Settings** only when a compatible model reports
the current value on this connection. The highlighted choice follows the
AirPods' report. If the pair sends no reply, it stays on the last reported
value. Sleep Detection requires a recognized public build starting with
version 8 or later. These settings still need a Linux hardware check.

The connection indicator tracks the AirPods control service. Music can
continue over Bluetooth after the controls disconnect. When you reinsert
your earbuds, LibrePods keeps an active stereo or call profile. If it
turned stereo off on removal, it tries to restore the previous codec.

**Conversational Awareness** lowers the volume on the active AirPods output.
If you mute it or adjust the volume while speaking, LibrePods keeps your
change. When you switch outputs, the new output keeps its own volume.

**One Bud ANC Mode** requests noise cancellation when wearing one AirPod.
The effect still needs a listening check on compatible earbuds.

## Listening mode shortcuts

With LibrePods running, use one of these commands. When configuring a desktop
shortcut, give the full path to the executable.

```sh
./linux/build/librepods-ctl noise:anc
./linux/build/librepods-ctl noise:transparency
./linux/build/librepods-ctl noise:adaptive
./linux/build/librepods-ctl noise:off
```

The command exits with status 0 once the desktop app queues the full request
on the AirPods connection. Check the tray menu for the mode the AirPods
report. Shortcuts use the same available modes as the window and tray.

An invalid command or extra argument returns status 2. An unavailable mode,
missing desktop app, disconnected AirPods, failed write or missing reply
returns status 1.
Use the desktop app and command from the same build.

## If stem presses do not reach the media player

Use one integration for Bluetooth playback controls per desktop session.

For **PulseAudio with BlueZ’s MPRIS proxy**, run `mpris-proxy` in your desktop
session while using a player with MPRIS support.

For **WirePlumber 0.5 or later**, save the snippet below in
`~/.config/wireplumber/wireplumber.conf.d/51-bluez-avrcp.conf`. Restart
WirePlumber with `systemctl --user restart wireplumber`. This briefly
interrupts audio.

```conf
monitor.bluez.properties = {
  bluez5.dummy-avrcp-player = true
}
```

## Run the tests

The device state, command, audio profile and single-instance tests run offline.
The conversation volume test needs `pulseaudio`, `pactl` and `dbus-run-session` (`pulseaudio`,
`pulseaudio-utils` and `dbus-daemon` on Debian or Ubuntu). It runs a test
player on a private session bus and uses a temporary virtual audio output.

```sh
cmake -S linux -B linux/build -G Ninja -DBUILD_TESTING=ON
cmake --build linux/build
ctest --test-dir linux/build --output-on-failure
```
