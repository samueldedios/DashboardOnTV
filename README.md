<div align="center">

<img src="app/src/main/assets/icon.png" width="96" alt="">

# DashboardOnTV

**El estado de tu red y tu homelab en la pantalla de inicio del televisor, junto a HDMI, la antena y tus apps.**

[![Pruebas](https://github.com/samueldedios/DashboardOnTV/actions/workflows/pruebas.yml/badge.svg?branch=develop)](https://github.com/samueldedios/DashboardOnTV/actions/workflows/pruebas.yml)
[![Versión](https://img.shields.io/github/v/release/samueldedios/DashboardOnTV?include_prereleases&label=versi%C3%B3n)](https://github.com/samueldedios/DashboardOnTV/releases)
[![Licencia: GPL-3.0](https://img.shields.io/badge/licencia-GPL--3.0-blue)](LICENSE)
![Android 6 o posterior](https://img.shields.io/badge/Android-6%20o%20posterior-3ddc84)

**Español** · [English](README.en.md) · [Português](README.pt.md)

[Descargar](#descargar) · [Primeros pasos](#primeros-pasos) · [Cómo funciona](#cómo-funciona) · [Documentación](#documentación) · [Contribuir](#contribuir)

</div>

![Pantalla de inicio con datos de ejemplo](docs/img/inicio.png)

DashboardOnTV es una pantalla de inicio (*launcher*) libre para Google TV, Android TV y TV box. Al encender el televisor ves tus cámaras y si algo se cayó, y desde ahí mismo cambias a HDMI o abres YouTube. No depende de la nube ni envía estadísticas; solo consulta GitHub para buscar actualizaciones.

> [!WARNING]
> **En desarrollo.** Se ha probado con pruebas automáticas, emuladores de Android TV y equipos simulados, pero todavía no en un televisor real. Conserva el launcher original para poder [volver atrás](docs/instalar.md#volver-atrás).

## Qué hace

- **Muestra cuatro cámaras** en la primera vista, y cualquiera a pantalla completa.
- **Avisa qué se cayó:** los equipos sin respuesta van primero, en rojo y con el tiempo que llevan así.
- **Resume tu red:** tráfico de Internet de la última hora, servidores, DNS, NAS y contenedores, con el detalle de cada equipo.
- **Conserva el televisor:** entradas HDMI, antena y apps en la misma pantalla.
- **Se maneja con el celular:** un código QR abre un control remoto en el navegador, sin instalar nada.
- **Protege la configuración:** la familia usa el control; cambiar algo exige la contraseña del administrador.
- **Se instala paso a paso:** un asistente pide permisos, servidor y contraseña, y termina en el celular.
- **Se actualiza sola** desde las versiones publicadas aquí.
- **Habla español, inglés y portugués.**

<p align="center">
  <img src="docs/img/control.png" width="260" alt="Control remoto en el celular">
</p>

### Por comprobar

- Televisores TCL y TV box reales.
- Grabadores y cámaras reales. El video se ha probado con cámaras simuladas en Android TV 11 y 14 emulados.

## Descargar

**[Ir a las descargas](https://github.com/samueldedios/DashboardOnTV/releases)** y elegir el archivo `.apk` de la versión más reciente. Si la página está vacía, aún no se publicó la primera versión; mientras tanto puedes [compilarla](docs/desarrollo.md).

| Versión | Ejemplo | Para quién |
| --- | --- | --- |
| Estable | `0.7.104` | Uso diario. Sale de la rama `main` |
| De desarrollo | `0.7.103-dev` | Probar lo último. Sale de la rama `develop` |

## Primeros pasos

Necesitas un equipo con Android 6 o posterior y una PC con [ADB](https://developer.android.com/tools/adb) en la misma red.

1. Activa la depuración en la TV e instala la app:

   ```shell
   adb connect IP_DE_LA_TV:5555
   adb install -r dashboardontv-VERSION.apk
   ```

2. Ábrela y sigue el asistente. Sin configurar nada, muestra datos de ejemplo.
3. Escanea el código QR y termina la configuración en el celular.
4. Para que sea la pantalla de inicio, sigue la [guía de instalación](docs/instalar.md). Explica también los permisos y cómo volver atrás.

¿Aún no tienes un servidor? La [guía del servidor](homeassistant/README.md) instala Home Assistant con Docker.

## Cómo funciona

Un servidor de tu red vigila los equipos y la TV solo muestra el resultado. Así el televisor trabaja poco y las claves de los equipos se quedan en el servidor.

```mermaid
flowchart LR
    subgraph red["Equipos de tu red"]
        direction TB
        E1["MikroTik, AdGuard Home, Proxmox,<br/>NAS, Docker, qBittorrent"]
        E2["Grabador y cámaras"]
    end
    subgraph servidor["Servidor con Docker"]
        direction TB
        HA["Home Assistant<br/>o Homepage"]
        GO["go2rtc<br/>une 4 cámaras"]
    end
    subgraph tv["Televisor"]
        APP["DashboardOnTV"]
    end
    CEL["Celular o PC"]

    E1 --> HA
    E2 --> HA
    E2 --> GO
    HA -->|"estados"| APP
    GO -->|"un solo video"| APP
    CEL -->|"control y<br/>configuración"| APP
```

Las conexiones con el servidor se abren solo mientras el panel está en pantalla:

```mermaid
sequenceDiagram
    actor U as Persona
    participant TV as DashboardOnTV
    participant HA as Home Assistant
    U->>TV: Enciende la TV o presiona Inicio
    TV->>HA: Se conecta con un token
    HA-->>TV: Estado de todos los equipos
    loop Mientras el panel está en pantalla
        HA-->>TV: Avisa cada cambio
    end
    U->>TV: Abre YouTube o HDMI
    TV->>HA: Cierra la conexión
```

Si el servidor deja de responder, quedan los últimos datos en gris con su hora. HDMI y las apps siguen funcionando.

Cada cambio aprobado llega solo a los televisores:

```mermaid
flowchart LR
    C["Cambio en<br/>develop o main"] --> P["Pruebas<br/>automáticas"]
    P -->|"pasan"| F["Versión firmada<br/>en Releases"]
    F --> A["La TV avisa<br/>y se actualiza"]
    P -->|"fallan"| X["No se publica"]
```

## Tecnologías

| Parte | Con qué está hecha |
| --- | --- |
| App | [Kotlin](https://kotlinlang.org/) y vistas nativas de Android |
| Datos | [Home Assistant](https://www.home-assistant.io/) por WebSocket ([Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket)), [Homepage](https://gethomepage.dev/) por HTTP |
| Video de cámaras | [AndroidX Media3](https://github.com/androidx/media) en la TV; [go2rtc](https://github.com/AlexxIT/go2rtc) y [FFmpeg](https://ffmpeg.org/) en el servidor |
| Servidor | [Docker Compose](https://docs.docker.com/compose/) |
| Control en el celular | HTML, CSS y JavaScript sin dependencias; protocolo Android TV Remote; [QR de Nayuki](https://www.nayuki.io/page/qr-code-generator-library) |
| Pruebas | [JUnit](https://junit.org/), [Robolectric](https://robolectric.org/) y emuladores de Android TV |
| Publicación | [Gradle](https://gradle.org/) y [GitHub Actions](https://docs.github.com/actions) |

## Documentación

| Guía | Contenido |
| --- | --- |
| [Instalar y actualizar](docs/instalar.md) | ADB, permisos, asistente, actualizaciones y vuelta atrás |
| [Servidor](homeassistant/README.md) | Home Assistant con Docker, equipos y cámaras |
| [Configurar el panel](docs/configurar.md) | Home Assistant, Homepage, consulta directa y cámaras |
| [Control remoto](docs/control-remoto.md) | QR, permisos de cada persona y encendido |
| [Desarrollo](docs/desarrollo.md) | Compilar, probar y publicar |

## Contribuir

Los aportes son bienvenidos en español, inglés o portugués.

1. Cuenta tu idea o el error en un [issue](https://github.com/samueldedios/DashboardOnTV/issues). Si es un error, indica el modelo de TV, la versión de Android y la de la app.
2. Crea tu rama desde `develop` y envía el pull request a `develop`. `main` solo recibe versiones estables.
3. Antes de enviarlo, ejecuta `./gradlew assembleDebug testDebugUnitTest`. No necesitas tener los equipos: la app trae datos de ejemplo y las pruebas los simulan.

No incluyas direcciones, claves ni capturas de una red real.

## Seguridad

La web de la TV usa HTTP y está pensada solo para la red local. No abras a Internet su puerto ni los del servidor. Usa en cada equipo un usuario de solo lectura.

## Licencia y créditos

Copyright (C) 2026 samueldedios. Software libre bajo la [GPL, versión 3](LICENSE), sin garantía.

El panel se inspira en [Homepage](https://github.com/gethomepage/homepage). Las bibliotecas, tipografías y proyectos de referencia, con sus licencias, están en [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Las marcas mencionadas pertenecen a sus dueños; este proyecto no está afiliado a ellas.
