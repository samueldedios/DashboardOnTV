# SPDX-License-Identifier: GPL-3.0-only
"""Televisor simulado para probar TvRemote. Usa los mensajes de androidtvremote2 como implementación independiente.

pip install androidtvremote2 && python tools/tv_simulada.py CARPETA
Escribe en CARPETA el código de vínculo (codigo) y las teclas recibidas (teclas) y el texto (texto)
Si existe el archivo "abrir", la siguiente tecla abre un cuadro de texto.
"""
import hashlib, os, secrets, socket, ssl, sys, threading, time
from cryptography import x509
from androidtvremote2.certificate_generator import generate_selfsigned_cert
from androidtvremote2.polo_pb2 import OuterMessage, Options
from androidtvremote2.remotemessage_pb2 import RemoteMessage

d = sys.argv[1]
cert, key = generate_selfsigned_cert("tv")
open(f"{d}/tv.pem", "wb").write(cert + key)
paired = set()

def ctx(accept):
    c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    c.load_cert_chain(f"{d}/tv.pem")
    c.verify_mode = ssl.CERT_REQUIRED
    if accept: c.load_verify_locations(cadata="".join(accept))
    return c

def read(s):
    n = shift = 0
    while True:
        b = s.recv(1)
        if not b: raise EOFError
        n |= (b[0] & 127) << shift; shift += 7
        if b[0] < 128: break
    data = b""
    while len(data) < n:
        part = s.recv(n - len(data))
        if not part: raise EOFError
        data += part
    return data

lock = threading.Lock()
def send(s, m):
    raw = m.SerializeToString(); n = len(raw); h = b""
    while n > 127: h += bytes([n & 127 | 128]); n >>= 7
    with lock: s.sendall(h + bytes([n]) + raw)

def nums(c):
    p = c.public_key().public_numbers()
    return [v.to_bytes((v.bit_length() + 7) // 8, "big") for v in (p.n, p.e)]

def polo():
    m = OuterMessage(); m.protocol_version = 2; m.status = 200
    return m

def pair(raw):
    from OpenSSL import SSL
    c = SSL.Context(SSL.TLS_SERVER_METHOD)
    c.use_certificate_file(f"{d}/tv.pem"); c.use_privatekey_file(f"{d}/tv.pem")
    c.set_verify(SSL.VERIFY_PEER | SSL.VERIFY_FAIL_IF_NO_PEER_CERT, lambda *a: True)
    s = SSL.Connection(c, raw); s.set_accept_state(); s.do_handshake()
    client = s.get_peer_certificate().to_cryptography()
    code = secrets.token_hex(2)
    digest = hashlib.sha256(b"".join(nums(client) + nums(x509.load_pem_x509_certificate(cert))) + bytes.fromhex(code)).digest()
    while True:
        m = OuterMessage(); m.ParseFromString(read(s)); r = polo()
        if m.HasField("pairing_request"):
            assert m.pairing_request.service_name == "atvremote"
            r.pairing_request_ack.server_name = "tv"
        elif m.HasField("options"):
            assert m.options.input_encodings[0].type == Options.Encoding.ENCODING_TYPE_HEXADECIMAL
            assert m.options.input_encodings[0].symbol_length == 6
            e = r.options.output_encodings.add(); e.type = 3; e.symbol_length = 6
        elif m.HasField("configuration"):
            assert m.configuration.client_role == 1
            open(f"{d}/codigo", "w").write((digest[:1].hex() + code).upper())
            r.configuration_ack.SetInParent()
        elif m.HasField("secret"):
            ok = m.secret.secret == digest
            if ok:
                from cryptography.hazmat.primitives.serialization import Encoding
                paired.add(client.public_bytes(Encoding.PEM).decode()); r.secret_ack.secret = digest
            else: r.status = 402
            send(s, r); return
        send(s, r)

def keys(raw):
    s = ctx(paired).wrap_socket(raw, server_side=True)
    m = RemoteMessage(); m.remote_configure.code1 = 615; m.remote_configure.device_info.model = "TV"; send(s, m)
    def ping():
        try:
            while True:
                time.sleep(2); p = RemoteMessage(); p.remote_ping_request.val1 = 300; send(s, p)
        except OSError: pass
    while True:
        m = RemoteMessage(); m.ParseFromString(read(s)); r = RemoteMessage()
        if m.HasField("remote_configure"):
            assert m.remote_configure.device_info.package_name == "atvremote"
            r.remote_set_active.active = 615; send(s, r)
        elif m.HasField("remote_set_active"):
            r.remote_start.started = True; send(s, r); threading.Thread(target=ping, daemon=True).start()
        elif m.HasField("remote_ping_response"): assert m.remote_ping_response.val1 == 300
        elif m.HasField("remote_key_inject"):
            open(f"{d}/teclas", "a").write(f"{m.remote_key_inject.key_code}:{m.remote_key_inject.direction} ")
            if os.path.exists(f"{d}/abrir"):
                r.remote_ime_batch_edit.ime_counter = 7; r.remote_ime_batch_edit.field_counter = 3; send(s, r)
        elif m.HasField("remote_ime_batch_edit"):
            e = m.remote_ime_batch_edit
            assert (e.ime_counter, e.field_counter) == (7, 3)
            open(f"{d}/texto", "w").write(e.edit_info[0].text_field_status.value)

def serve(port, handler):
    l = socket.create_server(("127.0.0.1", port))
    def one(c):
        try: handler(c)
        except Exception as e: print(port, type(e).__name__, e, flush=True); c.close()
    while True: threading.Thread(target=one, args=(l.accept()[0],), daemon=True).start()

threading.Thread(target=serve, args=(16467, pair), daemon=True).start()
print("lista", flush=True)
serve(16466, keys)
