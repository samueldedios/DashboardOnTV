# Avisos de terceros

- **[Homepage](https://github.com/gethomepage/homepage)** (GPL-3.0): referencia para el panel y para las consultas a MikroTik, AdGuard Home y qBittorrent. Estas consultas se escribieron de nuevo en Kotlin en `Probe.kt`; no se incluye su código.
- **[Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket)** (MIT) y **[SLF4J](https://www.slf4j.org/)** (MIT): conexión con Home Assistant. Incluidas en la app; sus licencias están en `app/src/main/assets/licencias-mit.txt`.
- **[QR Code generator](https://www.nayuki.io/page/qr-code-generator-library)** de Project Nayuki (MIT): dibuja el código QR. Incluida en la app; licencia en `app/src/main/assets/licencias-mit.txt`.
- **[Manrope](https://github.com/googlefonts/manrope)** (SIL Open Font License 1.1): tipografía incluida en la app. Licencia en `app/src/main/assets/manrope-OFL.txt`.
- **[Inter](https://github.com/rsms/inter)**, **[Lexend](https://github.com/googlefonts/lexend)** y **[Outfit](https://github.com/Outfitio/Outfit-Fonts)** (SIL Open Font License 1.1): tipografías incluidas en la app, con sus licencias en `app/src/main/assets/*-OFL.txt`. Inter se redujo a los caracteres latinos.
- **[AndroidX Media3](https://github.com/androidx/media)** (Apache-2.0): reproduce el video de las cámaras. Incluida en la app.
- **[Kotlin](https://github.com/JetBrains/kotlin)** (Apache-2.0): biblioteca estándar incluida en la app.
- **[androidtvremote2](https://github.com/tronikos/androidtvremote2)** (Apache-2.0): referencia del protocolo de control remoto. Solo se usa en las pruebas.

El servidor de la carpeta `homeassistant/` usa **[Home Assistant](https://github.com/home-assistant/core)** (Apache-2.0), **[go2rtc](https://github.com/AlexxIT/go2rtc)** (MIT) y **[FFmpeg](https://ffmpeg.org/legal.html)** (LGPL-2.1 o GPL, según su compilación). Docker los descarga de sus autores; este repositorio no los incluye.
