# SPDX-License-Identifier: GPL-3.0-only
"""Compara dos capturas. Uso: comparar_zona.py a.png b.png mueve|quieto [todo]

Sin "todo", mira solo el cuadro de la primera cámara en el inicio.
"""
import sys

from PIL import Image, ImageChops

ZONA = (0, 0, 960, 540) if "todo" in sys.argv[4:] else (50, 140, 300, 270)
a, b = (Image.open(p).convert("RGB").resize((960, 540)).crop(ZONA) for p in sys.argv[1:3])
cambio = sum(1 for p in ImageChops.difference(a, b).getdata() if max(p) > 24)
print(sys.argv[1], sys.argv[3], cambio)
sys.exit((cambio > 100) != (sys.argv[3] == "mueve"))
