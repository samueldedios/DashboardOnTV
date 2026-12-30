#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Uso: probar_actualizacion.sh carpeta api. La carpeta tiene 101.apk (instalada) y 102.apk (publicada).
set -euo pipefail
dir=$1 api=$2 app=com.samueldedios.dashboardontv
python3 "$(dirname "$0")/publicaciones_simuladas.py" "$dir/102.apk" & server=$!
trap 'kill $server' EXIT

version() { adb shell dumpsys package $app | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -1; }
shot() { adb exec-out screencap -p > "$dir/$1.png"; }

adb install "$dir/101.apk"
adb shell appops set $app REQUEST_INSTALL_PACKAGES allow
adb shell cmd package set-home-activity --user 0 $app/.MainActivity
adb shell am start -W -n $app/.MainActivity
[ "$(version)" = 101 ]
for i in 1 2 3 4 5 6; do shot "aviso-$i"; sleep 1; done

pedido=no
for _ in $(seq 40); do
  [ "$(version)" = 102 ] && break
  if [ $pedido = no ] && adb shell dumpsys activity activities | grep -E 'ResumedActivity' | grep -qi packageinstaller; then
    pedido=si
    sleep 2; shot confirmar
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null
    adb shell cat /sdcard/ui.xml > "$dir/ui.xml"
    # Toca el botón de instalar o actualizar por su posición.
    read -r x y < <(python3 - "$dir/ui.xml" <<'P'
import re, sys
for node in re.findall(r"<node [^>]*>", open(sys.argv[1]).read()):
    if re.search(r'text="(install|update)"', node, re.I):
        a, b, c, d = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        print((a + c) // 2, (b + d) // 2)
        break
P
)
    adb shell input tap "$x" "$y"
  fi
  sleep 1
done
sleep 6; shot despues
echo "API $api: versión $(version), confirmación pedida: $pedido"
adb shell dumpsys activity activities | grep -E 'ResumedActivity' || true
adb logcat -d -b crash | tail -30
[ "$(version)" = 102 ]
# Android 11 o anterior siempre pregunta; desde Android 12, nunca.
if [ "$api" -ge 31 ]; then [ $pedido = no ]; else [ $pedido = si ]; fi
adb shell dumpsys activity activities | grep -E 'ResumedActivity' | grep -q $app
