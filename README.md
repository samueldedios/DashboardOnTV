# DashboardOnTV

Launcher minimalista para televisores TCL, Google TV, Android TV y TV box (Android 6 o posterior).

Versión de prueba 0.3, en español, inglés y portugués: muestra las apps instaladas, cambia a las entradas HDMI que el equipo expone, captura el botón Inicio y ofrece un control remoto web con PIN. El panel de red todavía no está incluido.

## Instalar por ADB

Si instalaste la versión 0.1 o 0.2 (SDC Launcher), primero devuelve el inicio al launcher original y desinstálala con `adb uninstall com.samueldedios.sdclauncher`.

Activa la depuración en la TV (Ajustes, opciones para desarrolladores) y conecta la PC a la misma red.

```shell
adb connect IP_DE_LA_TV:5555
adb install -r dashboardontv-0.3.apk
```

Anota el launcher actual antes de cambiarlo. Lo necesitarás para volver atrás:

```shell
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
```

Define DashboardOnTV como inicio:

```shell
adb shell cmd package set-home-activity --user 0 com.samueldedios.dashboardontv/.MainActivity
```

Presiona Inicio en el control. Si vuelve la pantalla original, activa la captura del botón. Primero mira qué servicios de accesibilidad ya están activos:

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

## Volver atrás

```shell
adb shell cmd package set-home-activity --user 0 LAUNCHER_ANOTADO
adb uninstall com.samueldedios.dashboardontv
```

## Control remoto web

1. Abre en el celular la dirección que muestra la TV e ingresa el PIN.
2. Pulsa "Mostrar código en la TV" y escribe el código de seis caracteres. Solo se hace una vez.

Las teclas pasan por el servicio de control remoto de Google que traen los equipos con Google TV y Android TV. En los TV box sin ese servicio solo funcionan el volumen y, con la captura de Inicio activa, Inicio y Atrás. Desde Android 13 también funcionan las flechas y OK.

La web usa HTTP dentro de la red local. No abras su puerto a Internet.

## Compilar y probar

Requiere JDK 17 o posterior y el SDK de Android 35.

```shell
./gradlew assembleDebug testDebugUnitTest
```

La prueba de vínculo necesita el televisor simulado:

```shell
pip install androidtvremote2 pyopenssl
mkdir -p /tmp/sim && python tools/tv_simulada.py /tmp/sim &
TV_SIMULADA=/tmp/sim ./gradlew testDebugUnitTest
```

## Licencia

Copyright (C) 2026 samueldedios. Este programa es software libre bajo la [GPL, versión 3](LICENSE), y se distribuye sin garantía.

El APK incluye la biblioteca estándar de Kotlin (Apache-2.0, compatible con GPL-3.0). JUnit y androidtvremote2 se usan solo en las pruebas y no se distribuyen con la app.
