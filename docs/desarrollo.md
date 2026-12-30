# Desarrollo

[Volver a la portada](../README.md)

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
