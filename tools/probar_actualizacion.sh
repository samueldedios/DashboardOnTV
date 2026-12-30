#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Uso: probar_actualizacion.sh carpeta api. La carpeta tiene 101.apk (instalada) y 102.apk (publicada).
set -euo pipefail
dir=$1 api=$2 app=com.samueldedios.dashboardontv tools=$(dirname "$0")
python3 "$tools/publicaciones_simuladas.py" "$dir/102.apk" & server=$!
trap 'kill $server' EXIT

version() { adb shell dumpsys package $app | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -1; }
shot() { adb exec-out screencap -p > "$dir/$1.png"; }
resumed() { adb shell dumpsys activity activities | grep ResumedActivity || true; }

# Toca el primer elemento de la pantalla que coincide con la expresión.
tap() {
  local at=
  for _ in $(seq 15); do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    adb shell cat /sdcard/ui.xml > "$dir/ui.xml" || true
    at=$(python3 "$tools/buscar_en_pantalla.py" "$dir/ui.xml" "$1")
    [ -n "$at" ] && break
    sleep 1
  done
  if [ -z "$at" ]; then
    echo "No aparece: $1. En pantalla:"
    grep -oE '(text|content-desc)="[^"]+"' "$dir/ui.xml" || true
    resumed; adb logcat -d -b crash | tail -20; shot error; return 1
  fi
  # shellcheck disable=SC2086
  adb shell input tap $at
}

adb install "$dir/101.apk"
adb shell appops set $app REQUEST_INSTALL_PACKAGES allow
adb shell cmd package set-home-activity --user 0 $app/.MainActivity
# Sin teclado en pantalla: taparía los campos y aquí se escribe por adb.
for ime in $(adb shell ime list -s | tr -d '\r'); do adb shell ime disable "$ime"; done
# Como indica la guía: sin esto, el launcher del fabricante recupera el botón Inicio.
adb shell settings put secure enabled_accessibility_services $app/$app.HomeKeyService
adb shell settings put secure accessibility_enabled 1
adb shell am start -W -n $app/.MainActivity
[ "$(version)" = 101 ]

# El asistente inicial. Mientras está abierto no debe instalarse nada.
tap 'text="Next"'
tap 'text="Later"'
# Con el control: abajo está la contraseña y, a su derecha, la repetición.
tap 'content-desc="User"'
sleep 1; adb shell input text admin
adb shell input keyevent KEYCODE_DPAD_DOWN
sleep 1; adb shell input text prueba1234
adb shell input keyevent KEYCODE_DPAD_RIGHT
sleep 1; adb shell input text prueba1234
# Android 14 puede volver a mostrar un teclado: Atrás lo cierra y deja ver los botones.
if adb shell dumpsys input_method | grep -q 'mInputShown=true'; then echo "Teclado abierto"; adb shell input keyevent KEYCODE_BACK; sleep 2; fi
shot asistente
tap 'text="Create"'
tap 'text="Finish"'
[ "$(version)" = 101 ]
# Al terminar el asistente se abre el panel, y ahí avisa y actualiza.
for i in 1 2 3 4 5 6; do shot "aviso-$i"; done

pedido=no
for _ in $(seq 40); do
  [ "$(version)" = 102 ] && break
  if [ $pedido = no ] && resumed | grep -qi packageinstaller; then
    pedido=si
    sleep 2; shot confirmar
    tap 'text="(install|update)"'
  fi
  sleep 1
done
# Android cierra la app al reemplazarla; tiene que volver sola al panel.
for _ in $(seq 20); do sleep 1; resumed | grep -q $app && break; done
sleep 2; shot despues
echo "API $api: versión $(version), confirmación pedida: $pedido"
resumed
adb logcat -d -b crash | tail -30
[ "$(version)" = 102 ]
# Android 11 o anterior siempre pregunta; desde Android 12, nunca.
if [ "$api" -ge 31 ]; then [ $pedido = no ]; else [ $pedido = si ]; fi
resumed | grep -q $app
