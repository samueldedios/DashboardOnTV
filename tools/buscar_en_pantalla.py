# SPDX-License-Identifier: GPL-3.0-only
"""Escribe el centro del primer elemento que coincide. Uso: buscar_en_pantalla.py volcado.xml expresión"""
import re
import sys

for node in re.findall(r"<node [^>]*>", open(sys.argv[1], encoding="utf-8").read()):
    if re.search(sys.argv[2], node, re.I):
        a, b, c, d = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        print((a + c) // 2, (b + d) // 2)
        break
