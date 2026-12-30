# SPDX-License-Identifier: GPL-3.0-only
"""Compara el cuadro de la primera cámara en dos capturas. Uso: comparar_zona.py a.png b.png mueve|quieto"""
import sys

from PIL import Image, ImageChops

a, b = (Image.open(p).convert("RGB").resize((960, 540)).crop((50, 140, 300, 270)) for p in sys.argv[1:3])
cambio = sum(1 for p in ImageChops.difference(a, b).getdata() if max(p) > 24)
print(sys.argv[1], sys.argv[3], cambio)
sys.exit((cambio > 100) != (sys.argv[3] == "mueve"))
