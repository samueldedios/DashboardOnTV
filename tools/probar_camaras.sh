#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Uso: probar_camaras.sh app.apk carpeta. Necesita un Android TV conectado por adb y Docker.
# Configura la app por su web, muestra cuatro cámaras simuladas y comprueba que el video se mueve, se corta y vuelve.
set -euo pipefail
apk=$1 dir=$2 app=com.samueldedios.dashboardontv tools=$(dirname "$0")
mkdir -p "$dir"
cd "$tools/../homeassistant"
fuente() { echo "exec:ffmpeg -hide_banner -re -f lavfi -i $1=s=640x360:r=12 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 12 -f rtsp {output}"; }
cat > .env <<FIN
VIDEO_CLAVE=prueba
CAMARA_1='$(fuente testsrc)'
CAMARA_2='$(fuente testsrc2)'
CAMARA_3=
CAMARA_4='$(fuente mandelbrot)'
NOMBRE_1=Entrada
NOMBRE_2=Cochera
NOMBRE_3=Patio
NOMBRE_4=Sala
FIN
camaras() { docker compose --profile camaras "$@"; }
camaras up -d camaras
cd - >/dev/null
trap 'cd "$tools/../homeassistant"; camaras logs camaras | tail -30; camaras down; rm -f .env' EXIT

shot() { adb exec-out screencap -p > "$dir/$1.png"; }
busca() {
  at=
  for _ in $(seq 15); do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    adb shell cat /sdcard/ui.xml > "$dir/ui.xml" || true
    at=$(python3 "$tools/buscar_en_pantalla.py" "$dir/ui.xml" "$1")
    [ -n "$at" ] && break
    sleep 1
  done
  [ -n "$at" ] || { echo "No aparece: $1"; shot error; adb logcat -d -b crash | tail -20; return 1; }
}
tap() {
  busca "$1"
  # shellcheck disable=SC2086
  adb shell input tap $at
}
api() { curl -sS --fail-with-body -H "X-Token: ${token:-}" "http://127.0.0.1:8787/api/$1" "${@:2}"; echo; }
# Compara dos capturas en una zona: mueve, quieto.
zona() { python3 "$tools/comparar_zona.py" "$dir/$2.png" "$dir/$3.png" "$1" ${4:-}; }

adb install "$apk"
adb shell am start -W -n $app/.MainActivity
tap 'text="Next"'
adb forward tcp:8787 tcp:8787
pin=$(adb shell run-as $app cat shared_prefs/control.xml | sed -n 's/.*name="pin">\([0-9]*\)<.*/\1/p')
token=$(api login -d "pin=$pin" | sed 's/.*:"\(.*\)".*/\1/')
token=$(api admin -d user=admin -d password=prueba1234 | sed 's/.*:"\(.*\)".*/\1/')
! api cameras -d address=10.0.2.2 -d pass=equivocada
api cameras -d address=10.0.2.2 -d pass=prueba
api settings -d demo=false
tap 'text="Later"'; tap 'text="Next"'; tap 'text="Finish"'

sleep 40; shot video-1; sleep 2; shot video-2
zona mueve video-1 video-2
tap 'content-desc="Camera 1"'
sleep 15; shot completa-1; sleep 2; shot completa-2
zona mueve completa-1 completa-2 todo
adb shell input keyevent KEYCODE_BACK
sleep 25; shot vuelve-1; sleep 2; shot vuelve-2
zona mueve vuelve-1 vuelve-2
docker stop -t 1 camaras
sleep 15; shot corte-1; sleep 1; shot corte-2
zona quieto corte-1 corte-2
# Un cuadro congelado también está quieto: el aviso tiene que taparlo.
busca 'text="No camera video. Retrying…"'
docker start camaras
sleep 60; shot regreso-1; sleep 2; shot regreso-2
zona mueve regreso-1 regreso-2
adb logcat -d -b crash | tail -20
