<div align="center">

<img src="app/src/main/assets/icon.png" width="96" alt="">

# DashboardOnTV

**Your network and homelab status on the TV home screen, next to HDMI, antenna and your apps.**

[![Tests](https://github.com/samueldedios/DashboardOnTV/actions/workflows/pruebas.yml/badge.svg?branch=develop)](https://github.com/samueldedios/DashboardOnTV/actions/workflows/pruebas.yml)
[![Version](https://img.shields.io/github/v/release/samueldedios/DashboardOnTV?include_prereleases&label=version)](https://github.com/samueldedios/DashboardOnTV/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
![Android 6 or later](https://img.shields.io/badge/Android-6%20or%20later-3ddc84)

[Español](README.md) · **English** · [Português](README.pt.md)

[Download](#download) · [Getting started](#getting-started) · [How it works](#how-it-works) · [Documentation](#documentation) · [Contributing](#contributing)

</div>

![Home screen with sample data](docs/img/inicio.png)

DashboardOnTV is a free home screen (launcher) for Google TV, Android TV and TV boxes. Turn on the TV and you see your cameras and whether something is down, and from the same screen you switch to HDMI or open YouTube. It does not depend on the cloud or send statistics; it only contacts GitHub to look for updates.

> [!WARNING]
> **In development.** It has been tested with automated tests, Android TV emulators and simulated devices, but not yet on a real TV. Keep the original launcher so you can [go back](docs/instalar.md#volver-atrás).

## What it does

- **Shows four cameras** on the first screen, and any of them in full screen.
- **Tells you what is down:** devices that do not respond come first, in red, with how long they have been down.
- **Sums up your network:** Internet traffic for the last hour, servers, DNS, NAS and containers, with details for each device.
- **Keeps your TV a TV:** HDMI inputs, antenna and apps on the same screen.
- **Works from your phone:** a QR code opens a remote control in the browser, with nothing to install.
- **Protects the settings:** the family uses the remote; changing anything requires the administrator password.
- **Guides the setup:** a wizard asks for permissions, server and password, and finishes on the phone.
- **Updates itself** from the versions published here.
- **Speaks Spanish, English and Portuguese.**

<p align="center">
  <img src="docs/img/control.png" width="260" alt="Remote control on the phone">
</p>

### Still to be checked

- Real TCL TVs and TV boxes.
- Real recorders and cameras. Video has been tested with simulated cameras on emulated Android TV 11 and 14.

## Download

**[Go to the downloads](https://github.com/samueldedios/DashboardOnTV/releases)** and pick the `.apk` file of the latest version. If the page is empty, the first version has not been published yet; meanwhile you can [build it](docs/desarrollo.md).

| Version | Example | For |
| --- | --- | --- |
| Stable | `0.7.104` | Daily use. Built from the `main` branch |
| Development | `0.7.103-dev` | Trying the latest changes. Built from the `develop` branch |

## Getting started

You need a device with Android 6 or later and a PC with [ADB](https://developer.android.com/tools/adb) on the same network.

1. Turn on debugging on the TV and install the app:

   ```shell
   adb connect TV_IP_ADDRESS:5555
   adb install -r dashboardontv-VERSION.apk
   ```

2. Open it and follow the wizard. With nothing configured, it shows sample data.
3. Scan the QR code and finish the setup on your phone.
4. To make it the home screen, follow the [installation guide](docs/instalar.md) (in Spanish). It also covers permissions and how to go back.

No server yet? The [server guide](homeassistant/README.md) (in Spanish) installs Home Assistant with Docker.

## How it works

A server on your network watches the devices and the TV only shows the result. The TV does little work and the device passwords stay on the server.

```mermaid
flowchart LR
    subgraph red["Devices on your network"]
        direction TB
        E1["MikroTik, AdGuard Home, Proxmox,<br/>NAS, Docker, qBittorrent"]
        E2["Recorder and cameras"]
    end
    subgraph servidor["Server with Docker"]
        direction TB
        HA["Home Assistant<br/>or Homepage"]
        GO["go2rtc<br/>merges 4 cameras"]
    end
    subgraph tv["TV"]
        APP["DashboardOnTV"]
    end
    CEL["Phone or PC"]

    E1 --> HA
    E2 --> HA
    E2 --> GO
    HA -->|"status"| APP
    GO -->|"a single video"| APP
    CEL -->|"remote control<br/>and settings"| APP
```

The connections to the server are open only while the dashboard is on screen:

```mermaid
sequenceDiagram
    actor U as Person
    participant TV as DashboardOnTV
    participant HA as Home Assistant
    U->>TV: Turns on the TV or presses Home
    TV->>HA: Connects with a token
    HA-->>TV: Status of every device
    loop While the dashboard is on screen
        HA-->>TV: Reports each change
    end
    U->>TV: Opens YouTube or HDMI
    TV->>HA: Closes the connection
```

If the server stops responding, the last data stays in gray with its time. HDMI and apps keep working.

Every approved change reaches the TVs by itself:

```mermaid
flowchart LR
    C["Change in<br/>develop or main"] --> P["Automated<br/>tests"]
    P -->|"pass"| F["Signed version<br/>in Releases"]
    F --> A["The TV notifies<br/>and updates"]
    P -->|"fail"| X["Not published"]
```

## Technologies

| Part | Built with |
| --- | --- |
| App | [Kotlin](https://kotlinlang.org/) and native Android views |
| Data | [Home Assistant](https://www.home-assistant.io/) over WebSocket ([Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket)), [Homepage](https://gethomepage.dev/) over HTTP |
| Camera video | [AndroidX Media3](https://github.com/androidx/media) on the TV; [go2rtc](https://github.com/AlexxIT/go2rtc) and [FFmpeg](https://ffmpeg.org/) on the server |
| Server | [Docker Compose](https://docs.docker.com/compose/) |
| Phone remote | HTML, CSS and JavaScript with no dependencies; Android TV Remote protocol; [Nayuki QR](https://www.nayuki.io/page/qr-code-generator-library) |
| Tests | [JUnit](https://junit.org/), [Robolectric](https://robolectric.org/) and Android TV emulators |
| Publishing | [Gradle](https://gradle.org/) and [GitHub Actions](https://docs.github.com/actions) |

## Documentation

The guides are in Spanish. Translations are welcome.

| Guide | Contents |
| --- | --- |
| [Install and update](docs/instalar.md) | ADB, permissions, wizard, updates and going back |
| [Server](homeassistant/README.md) | Home Assistant with Docker, devices and cameras |
| [Set up the dashboard](docs/configurar.md) | Home Assistant, Homepage, direct polling and cameras |
| [Remote control](docs/control-remoto.md) | QR, what each person can do and turning the TV on |
| [Development](docs/desarrollo.md) | Building, testing and publishing |

## Contributing

Contributions are welcome in Spanish, English or Portuguese.

1. Describe your idea or the bug in an [issue](https://github.com/samueldedios/DashboardOnTV/issues). For a bug, include the TV model, the Android version and the app version.
2. Create your branch from `develop` and send the pull request to `develop`. `main` only receives stable versions.
3. Before sending it, run `./gradlew assembleDebug testDebugUnitTest`. You do not need the devices: the app includes sample data and the tests simulate them.

Do not include addresses, passwords or screenshots from a real network.

## Security

The TV web page uses HTTP and is meant for the local network only. Do not expose its port, or the server ports, to the Internet. Use a read-only user on each device.

## License and credits

Copyright (C) 2026 samueldedios. Free software under the [GPL, version 3](LICENSE), with no warranty.

The dashboard is inspired by [Homepage](https://github.com/gethomepage/homepage). Libraries, fonts and reference projects, with their licenses, are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The trademarks mentioned belong to their owners; this project is not affiliated with them.
