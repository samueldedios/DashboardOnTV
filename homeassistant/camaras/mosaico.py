# SPDX-License-Identifier: GPL-3.0-only
"""Une cuatro cámaras en un video de 1280x720.

Cada cámara tiene su propio decodificador. Si una se cae, su cuadro dice "Sin señal" y las demás siguen.
go2rtc ejecuta este programa cuando alguien abre el video y lo cierra cuando nadie lo ve.
"""
import os
import subprocess
import sys
import tempfile
import threading
import time

ANCHO, ALTO, CUADROS = 640, 360, 12
BRILLO, COLOR = ANCHO * ALTO, ANCHO * ALTO // 4
TOTAL = BRILLO + 2 * COLOR
FFMPEG = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin"]


def texto(contenido, opciones):
    """Filtro de texto. El contenido va en un archivo para no tener que escapar símbolos."""
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as f:
        f.write(contenido)
    return f"drawtext=textfile={f.name}:expansion=none:fontcolor=white:{opciones}"


class Camara:
    def __init__(self, numero):
        self.numero = numero
        self.etiqueta = texto(os.environ.get(f"NOMBRE_{numero}") or f"Cámara {numero}", "fontsize=20:x=12:y=h-32:box=1:boxcolor=black@0.5:boxborderw=6")
        self.sin_senal = subprocess.run(
            [*FFMPEG, "-f", "lavfi", "-i", f"color=c=0x1e242d:s={ANCHO}x{ALTO}", "-vf", self.etiqueta + "," + texto("Sin señal", "fontsize=26:x=(w-tw)/2:y=(h-th)/2"),
             "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "yuv420p", "pipe:1"], stdout=subprocess.PIPE, check=True).stdout
        self.cuadro, self.llego = self.sin_senal, 0.0
        if os.environ.get(f"CAMARA_{numero}"):
            threading.Thread(target=self.leer, daemon=True).start()

    def leer(self):
        espera = 5
        while True:
            proceso = subprocess.Popen(
                [*FFMPEG, "-rtsp_transport", "tcp", "-timeout", "8000000", "-i", f"rtsp://127.0.0.1:8554/cam{self.numero}", "-an",
                 "-vf", f"fps={CUADROS},scale={ANCHO}:{ALTO},{self.etiqueta}", "-f", "rawvideo", "-pix_fmt", "yuv420p", "pipe:1"], stdout=subprocess.PIPE)
            while len(cuadro := proceso.stdout.read(TOTAL)) == TOTAL:
                self.cuadro, self.llego, espera = cuadro, time.monotonic(), 5
            proceso.kill()
            proceso.wait()
            # Espera cada vez más: insistir con una clave equivocada hace que algunos grabadores bloqueen al servidor.
            time.sleep(espera)
            espera = min(espera * 2, 30)

    def actual(self):
        return self.cuadro if time.monotonic() - self.llego < 5 else self.sin_senal


def main(salida):
    camaras = [Camara(n) for n in range(1, 5)]
    # Los cuadros llegan uno debajo de otro, que es barato de armar aquí; ffmpeg los pone de a dos por fila.
    orden = f"split[a][b];[a]crop={ANCHO}:{2 * ALTO}:0:0,split[c][d];[b]crop={ANCHO}:{2 * ALTO}:0:{2 * ALTO},split[e][f];" + "".join(
        f"[{origen}]crop={ANCHO}:{ALTO}:0:{y}[{destino}];" for origen, y, destino in (("c", 0, "1"), ("d", ALTO, "2"), ("e", 0, "3"), ("f", ALTO, "4"))
    ) + "[1][2]hstack[x];[3][4]hstack[y];[x][y]vstack"
    video = subprocess.Popen(
        [*FFMPEG[:-1], "-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", f"{ANCHO}x{4 * ALTO}", "-r", str(CUADROS), "-i", "pipe:0", "-vf", orden,
         "-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-profile:v", "main", "-pix_fmt", "yuv420p", "-g", str(CUADROS), "-b:v", "2000k", "-maxrate", "2500k", "-bufsize", "2500k",
         "-f", "rtsp", "-rtsp_transport", "tcp", salida], stdin=subprocess.PIPE)
    siguiente = time.monotonic()
    try:
        while video.poll() is None:
            cuadros = [c.actual() for c in camaras]
            for desde, hasta in ((0, BRILLO), (BRILLO, BRILLO + COLOR), (BRILLO + COLOR, TOTAL)):
                for cuadro in cuadros:
                    video.stdin.write(memoryview(cuadro)[desde:hasta])
            siguiente = max(siguiente + 1 / CUADROS, time.monotonic() - 1)
            time.sleep(max(0, siguiente - time.monotonic()))
    except (BrokenPipeError, KeyboardInterrupt):
        pass
    finally:
        video.kill()


if __name__ == "__main__":
    main(sys.argv[1])
