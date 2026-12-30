# DashboardOnTV

Launcher minimalista para televisores TCL, Google TV, Android TV y TV box (Android 6 o posterior).

Demo 0.7, en español, inglés y portugués. La pantalla de inicio reúne las entradas HDMI que el equipo expone, las apps instaladas y el estado de la red y los equipos. Desde el celular se usa un control remoto web, y con el usuario administrador se configura todo.

La primera vez muestra **datos de ejemplo**, con un aviso en pantalla. Se apagan al conectar Home Assistant u Homepage, o al agregar el primer equipo real.

## Primer inicio

Un asistente en la TV pide cuatro cosas:

1. **Permisos.** Abre la pantalla de la TV donde se concede cada uno.
2. **Servidor.** La dirección de Home Assistant u Homepage. El token se pega después desde el celular.
3. **Usuario y contraseña** del administrador de la web.
4. **Código QR** para terminar la configuración en el celular.

Se puede repetir desde "Control en el celular", "Diagnóstico", con la contraseña de administrador.

### Qué permisos se dan en la TV y cuáles por ADB

| Permiso | Desde la TV | Si la TV no lo permite |
|---|---|---|
| Pantalla de inicio | Solo si el fabricante conserva esa opción. Muchos equipos con Google TV la quitan. | `set-home-activity`, más abajo |
| Botón Inicio (accesibilidad), necesario | En Ajustes, Accesibilidad. | Si aparece bloqueado (Android 13 o posterior): `adb shell appops set com.samueldedios.dashboardontv ACCESS_RESTRICTED_SETTINGS allow`, y se repite al reinstalar |
| Instalar actualizaciones | Con el botón del asistente, u Orígenes desconocidos en Ajustes. | `adb shell appops set com.samueldedios.dashboardontv REQUEST_INSTALL_PACKAGES allow` |
| Responder en reposo | Con el botón del asistente. | `adb shell dumpsys deviceidle whitelist +com.samueldedios.dashboardontv` |

## Instalar por ADB

Descarga el APK más reciente de [Releases](https://github.com/samueldedios/DashboardOnTV/releases).

Si tienes una versión anterior a la 0.7, desinstálala una única vez, porque cambió la firma: devuelve el inicio al launcher original y usa `adb uninstall com.samueldedios.dashboardontv` (o `com.samueldedios.sdclauncher`, en la 0.1 y la 0.2). Se pierde la configuración guardada en la TV.

Activa la depuración en la TV (Ajustes, opciones para desarrolladores) y conecta la PC a la misma red.

```shell
adb connect IP_DE_LA_TV:5555
adb install -r dashboardontv-VERSION.apk
adb shell appops set com.samueldedios.dashboardontv REQUEST_INSTALL_PACKAGES allow
```

La última línea autoriza a la app a instalar sus propias [actualizaciones](#actualizaciones).

Anota el launcher actual antes de cambiarlo. Lo necesitarás para volver atrás:

```shell
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
```

Define DashboardOnTV como inicio:

```shell
adb shell cmd package set-home-activity --user 0 com.samueldedios.dashboardontv/.MainActivity
```

Activa también la captura del botón Inicio. Sin ella, en Android TV 11 y 12 emulados el botón abrió el launcher de Google aunque el comando anterior respondió "Success". Primero mira qué servicios de accesibilidad ya están activos:

```shell
adb shell settings get secure enabled_accessibility_services
```

Si responde `null` o vacío:

```shell
adb shell settings put secure enabled_accessibility_services com.samueldedios.dashboardontv/com.samueldedios.dashboardontv.HomeKeyService
adb shell settings put secure accessibility_enabled 1
```

Si ya hay otros servicios, escribe primero esos y agrega el nuestro al final, separado por `:`. De lo contrario quedarían desactivados.

No desactives el launcher original (`pm disable-user`) hasta comprobar que Inicio abre DashboardOnTV, también después de reiniciar.

## Actualizaciones

La app busca versiones nuevas en GitHub al abrirse y cada seis horas. Si hay una, muestra un aviso de tres segundos en el inicio y la instala. Al terminar, otro aviso confirma la versión.

En **Configurar**, **Actualizaciones**, se elige qué recibe cada TV:

- **Desarrollo y estables**: las versiones de las ramas `develop` y `main`. Es la opción inicial.
- **Solo estables**: las de `main`.

Android no permite volver a una versión anterior. Al pasar a "Solo estables", la TV conserva la versión que tiene hasta que salga una estable más nueva.

| Android | Qué pasa al actualizar |
| --- | --- |
| 12 o posterior | Se instala sin preguntar, si se autorizó con el comando `appops` de arriba o en los ajustes de la TV (Orígenes desconocidos). |
| 11 o anterior | Android pide confirmar en la TV. Se pregunta una sola vez por versión; después se puede pedir desde la web. |

## Volver atrás

```shell
adb shell cmd package set-home-activity --user 0 LAUNCHER_ANOTADO
adb uninstall com.samueldedios.dashboardontv
```

## Configurar el panel

En la TV, elige **Control en el celular** y apunta la cámara al código. Entra a **Configurar** con el usuario administrador. Hay tres orígenes de datos.

Home Assistant y Homepage pueden funcionar a la vez:

- Un equipo que esté en ambos, con el mismo nombre o el único de su clase en cada uno, se muestra una sola vez, con la fuente que da más datos. En **Configurar** puedes separarlo.
- Si un servidor deja de responder, el otro sigue. Los equipos repetidos se leen del que funciona y los demás conservan su último dato, en gris.

### Desde Home Assistant (recomendado)

[Home Assistant](https://www.home-assistant.io/) vigila los equipos y avisa cada cambio por una sola conexión, abierta solo mientras el panel está en pantalla. La [guía](homeassistant/README.md) explica cómo instalarlo con Docker, qué integraciones agregar y cómo crear el token de solo lectura de la TV.

- Reconoce Proxmox (nodos, máquinas virtuales y contenedores), MikroTik, AdGuard Home, Portainer, qBittorrent, cámaras ONVIF, Ping y otras integraciones, y los sensores propios llamados `Panel <tarjeta> <medida>`.
- La tarjeta de Internet muestra la última hora de descarga y subida.
- Si Home Assistant deja de responder, quedan los últimos datos en gris, con su hora. Si ningún servidor responde y agregaste equipos en la consulta directa, se muestran esos.

Probado con Home Assistant 2026.12.4 y equipos simulados.

### Desde Homepage

Si ya usas [Homepage](https://gethomepage.dev/), escribe su dirección, por ejemplo `http://192.168.88.10:3000`. Homepage consulta los equipos y guarda sus claves; la TV solo le pide el resultado cada minuto, y solo mientras el panel está en pantalla.

- Si Homepage rechaza la dirección, agrégala a su variable `HOMEPAGE_ALLOWED_HOSTS` (por ejemplo `192.168.88.10:3000`) y reinícialo.
- Si tiene inicio de sesión con contraseña, escríbela al conectar. El acceso con OIDC no es compatible.
- De MikroTik, AdGuard Home y qBittorrent se muestran las medidas. Del resto, si están en línea, según el `siteMonitor`, `ping` o contenedor configurado en Homepage. Si solo tiene un enlace, la TV comprueba su puerto.
- Cada servicio se puede pasar a otra sección u ocultar.

Probado con Homepage 1.4.6 y 2.11.0.

### Consulta directa

La TV se conecta a cada equipo de la lista. Si también usas un servidor, estos equipos quedan de respaldo y solo se consultan cuando no responde. Cada uno se puede probar antes de guardarlo.

| Tipo | Qué muestra | Dirección |
| --- | --- | --- |
| MikroTik (RouterOS 7.1 o posterior) | Tiempo activo, CPU, memoria, alquileres DHCP | `https://192.168.88.1` |
| AdGuard Home | Consultas, bloqueadas, latencia | `http://192.168.88.2:3000` |
| qBittorrent | Descarga actual | `http://192.168.88.3:8080` |
| Ping | Latencia | `1.1.1.1` |
| Puerto (NAS, NVR, cámara, FileZilla, Docker) | En línea o sin respuesta | `192.168.88.4:554` |

En MikroTik usa un usuario de solo lectura con las políticas `read` y `rest-api` (si responde "Usuario o contraseña incorrectos", agrega `api`). Con HTTPS, la app recuerda el certificado del equipo la primera vez y avisa si cambia. Las contraseñas se guardan cifradas en la TV y la web nunca las devuelve.

El panel solo consulta los equipos mientras está en pantalla.

### Cámaras

La TV muestra cuatro cámaras a la izquierda del inicio, en un solo video que arma tu servidor. Prepáralo con la sección "Cámaras" de la [guía del servidor](homeassistant/README.md). Después, en **Configurar**, tarjeta **Cámaras**, escribe su dirección y la clave del video.

Con el control, elige una cámara y presiona OK para verla en toda la pantalla; Atrás vuelve. Si el video se corta, la TV lo avisa y reintenta sola. El video no tiene sonido.

A la derecha, los equipos que no responden van siempre primero. OK abre el detalle de cada uno, solo para mirar.

## Control remoto web

1. Apunta la cámara al código QR que está siempre arriba a la derecha en las pantallas de DashboardOnTV. Si cuesta leerlo de lejos, acércate o ábrelo en grande con OK. Sin cámara, el QR grande muestra la dirección y el PIN.
   Para no escanear otra vez, agrega la página a la pantalla de inicio del celular. Conviene reservar la IP de la TV en el router: si cambia, el acceso directo deja de abrir. En algunos celulares el acceso directo pide el PIN la primera vez.
2. Pulsa "Mostrar código en la TV" y escribe el código de seis caracteres. Solo se hace una vez.

Las teclas pasan por el servicio de control remoto de Google que traen los equipos con Google TV y Android TV. En los TV box sin ese servicio solo funcionan el volumen y, con la captura de Inicio activa, Inicio y Atrás. Desde Android 13 también funcionan las flechas y OK.

### Quién puede hacer qué

El QR y el PIN solo dan el control remoto y la lista de apps. Cualquiera que vea la TV y esté en tu red puede usarlos. Cambiar la configuración exige el usuario y la contraseña del administrador. En **Acceso y encendido** se cambian y se crea otro PIN, que saca a los demás celulares.

Si olvidas la contraseña, `adb shell pm clear com.samueldedios.dashboardontv` borra toda la configuración y vuelve a mostrar el asistente.

### Encender la TV

- **Desde su propia web:** solo si la TV mantiene la red y la app activas en reposo. Depende del modelo. La opción "Responder con la TV en reposo" lo favorece y gasta algo más de energía.
- **Desde otra TV con la app:** agrega la primera en **Otras pantallas** con su dirección MAC. Se enciende por Wake on LAN si el modelo lo admite y lo tiene activado.
- **Si está apagada del todo o desenchufada,** la web no puede encenderla.

Los números, colores, guía y grabación funcionan según lo que admita cada TV o app.

La web usa HTTP dentro de la red local. No abras su puerto a Internet.

## Compilar y probar

Requiere JDK 17 o posterior y el SDK de Android 35.

```shell
./gradlew assembleDebug testDebugUnitTest
```

Con `CAPTURAS=carpeta`, las pruebas guardan imágenes de las pantallas de la TV.

Con `HOMEPAGE_REAL=http://servidor:3000` (y `HOMEPAGE_CLAVE`, si tiene contraseña) también se prueba contra un Homepage real. Con `HA_REAL=http://servidor:8123` y `HA_TOKEN`, contra un Home Assistant real.

El flujo "Prueba de actualización" instala una versión en un Android TV emulado (11, 12 y 14) y comprueba que pasa sola a la siguiente.

La prueba de vínculo necesita el televisor simulado:

```shell
pip install androidtvremote2 pyopenssl
mkdir -p /tmp/sim && python tools/tv_simulada.py /tmp/sim &
TV_SIMULADA=/tmp/sim ./gradlew testDebugUnitTest
```

## Publicar una versión

Cada cambio de la app en `develop` o `main` publica solo una versión en Releases, después de pasar las pruebas: `0.7.103-dev` desde `develop`, `0.7.104` desde `main`. El último número lo pone GitHub Actions y siempre crece; los dos primeros se cambian en `app/build.gradle.kts`.

Se compila en un trabajo sin secretos y se firma en otro. Los secretos de la firma, `FIRMA_KEYSTORE` (la clave en base64) y `FIRMA_CLAVE` (su contraseña), están en el entorno `publicar`, que GitHub solo entrega a las ramas `develop` y `main`. Sin ellos no se publica.

La clave se crea una sola vez, en la PC de quien publica (Windows):

```shell
powershell -ExecutionPolicy Bypass -File .\tools\crear_clave.ps1
```

El script guarda una copia cifrada en Documentos y deja la contraseña en el portapapeles para un gestor de contraseñas. Si se pierde la clave, las TV no podrán actualizarse y habrá que reinstalar la app.

## Licencia

Copyright (C) 2026 samueldedios. Este programa es software libre bajo la [GPL, versión 3](LICENSE), y se distribuye sin garantía.

Los componentes de terceros y sus licencias están en [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
