# SPDX-License-Identifier: GPL-3.0-only
"""Imita GitHub CLI para probar crear_clave.ps1 sin tocar GitHub.

Como gh: anota cada pedido en GH_REGISTRO. Con --comprobar copia.p12 salida.txt, revisa lo anotado.
"""
import base64
import json
import os
import sys

LOG = os.environ["GH_REGISTRO"]
args = sys.argv[1:]

if args[:1] != ["--comprobar"]:
    # Solo se lee la entrada cuando el pedido la usa: si no, se comería lo que escribe la persona.
    data = sys.stdin.read() if args[:2] == ["secret", "set"] or "--input" in args else ""
    with open(LOG, "a", encoding="utf-8") as log:
        log.write(json.dumps({"args": args, "data": data}) + "\n")
    if ".permissions.admin" in args:
        print("true")
    if args[:2] == ["secret", "list"] and "--env" not in args:
        print("FIRMA_KEYSTORE")
    if "--jq" in args and any(a.endswith("deployment-branch-policies") for a in args):
        print("develop")
    sys.exit()

calls = [json.loads(line) for line in open(LOG, encoding="utf-8")]
joined = [" ".join(c["args"]) for c in calls]
sent = {c["args"][2]: c for c in calls if c["args"][:2] == ["secret", "set"]}
password = sent["FIRMA_CLAVE"]["data"].strip()
output = open(args[2], encoding="utf-8", errors="replace").read()
branches = [c for c in calls if any(a.startswith("name=") for a in c["args"])]
environment = next(c for c in calls if "--input" in c["args"])

assert base64.b64decode(sent["FIRMA_KEYSTORE"]["data"]) == open(args[1], "rb").read(), "la clave subida no es la guardada"
assert len(password) == 40 and password.isalnum(), "contraseña inesperada"
assert password not in output and not any(password in j for j in joined), "la contraseña quedó a la vista"
assert all("--env publicar" in " ".join(c["args"]) for c in sent.values()), "los secretos no van al entorno"
assert json.loads(environment["data"])["deployment_branch_policy"]["custom_branch_policies"] is True
assert [b["args"][-1] for b in branches] == ["name=main"], "solo faltaba main"
assert any(j.startswith("secret delete FIRMA_KEYSTORE") for j in joined), "no retiró el secreto anterior"
assert joined[-1].startswith("workflow run pruebas.yml"), "no pidió publicar"
print("Todo en orden:", len(calls), "pedidos")
