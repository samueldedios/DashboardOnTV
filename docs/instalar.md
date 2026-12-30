# Instalar y actualizar

[Volver a la portada](../README.md)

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
| Pantalla de inicio | Solo si el fabricante conserva esa opción. Muchos equipos con Google TV la quitan. | `set-home-activity`, más arriba |
| Botón Inicio (accesibilidad), necesario | En Ajustes, Accesibilidad. | Si aparece bloqueado (Android 13 o posterior): `adb shell appops set com.samueldedios.dashboardontv ACCESS_RESTRICTED_SETTINGS allow`, y se repite al reinstalar |
| Instalar actualizaciones | Con el botón del asistente, u Orígenes desconocidos en Ajustes. | `adb shell appops set com.samueldedios.dashboardontv REQUEST_INSTALL_PACKAGES allow` |
| Responder en reposo | Con el botón del asistente. | `adb shell dumpsys deviceidle whitelist +com.samueldedios.dashboardontv` |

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
