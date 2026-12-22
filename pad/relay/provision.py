"""Generate one offline pair. Never upload the two endpoint files to the relay."""
import argparse
import datetime as dt
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import secrets

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

parser = argparse.ArgumentParser()
parser.add_argument("address", type=ipaddress.IPv4Address)
parser.add_argument("directory", type=Path)
args = parser.parse_args()
os.umask(0o077)
args.directory.mkdir(mode=0o700)
now = dt.datetime.now(dt.timezone.utc)
key = ec.generate_private_key(ec.SECP256R1())
name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "Learn Harness Pad")])
cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
        .public_key(key.public_key()).serial_number(x509.random_serial_number())
        .not_valid_before(now - dt.timedelta(days=2)).not_valid_after(now + dt.timedelta(days=730))
        .add_extension(x509.SubjectAlternativeName([x509.IPAddress(args.address)]), critical=False)
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .sign(key, hashes.SHA256()))
pem = cert.public_bytes(serialization.Encoding.PEM)
(args.directory / "server.crt").write_bytes(pem)
(args.directory / "server.key").write_bytes(key.private_bytes(
    serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
pair = dict(url=f"wss://{args.address}/pad", ca=pem.decode(), key=secrets.token_hex(32))
with (args.directory / "pair.env").open("w", newline="\n") as env:
    for role in ("desktop", "pad"):
        token = secrets.token_urlsafe(32)
        env.write(f"{role.upper()}_HASH={hashlib.sha256(token.encode()).hexdigest()}\n")
        (args.directory / f"{role}.json").write_text(json.dumps(dict(pair, token=token)), encoding="utf8")
