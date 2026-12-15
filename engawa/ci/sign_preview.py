"""Stable P-256 APK signing identity. Invoke only on a trusted, disposable signing runner."""
import datetime
import hashlib
import os
import pathlib
import re
import subprocess
import sys
import tempfile

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization as ser
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

def identity(seed):
    if not re.fullmatch(rb"[!-~]{64,256}", seed) or len(set(seed)) < 12:
        raise ValueError("Set ENGAWA_SIGNING_SEED to 64+ random printable ASCII characters without spaces")
    # Fixed domain, key type, DER and certificate fields are part of the update protocol.
    scalar = int.from_bytes(hashlib.sha256(b"Engawa/dev.muse.plus/signing/v1\0" + seed).digest(), "big")
    key = ec.derive_private_key(scalar, ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Engawa Android")])
    certificate = (x509.CertificateBuilder().issuer_name(name).subject_name(name)
                   .public_key(key.public_key()).serial_number(1)
                   .not_valid_before(datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc))
                   .not_valid_after(datetime.datetime(2099, 1, 1, tzinfo=datetime.timezone.utc))
                   .sign(key, hashes.SHA256(), ecdsa_deterministic=True))
    return key, certificate

if __name__ == "__main__":
    source, dest, pin = sys.argv[1:]
    key, cert = identity(os.environ.pop("ENGAWA_SIGNING_SEED", "").encode())
    fingerprint = cert.fingerprint(hashes.SHA256()).hex()
    if pin != fingerprint and pin != "bootstrap":
        raise SystemExit("Wrong release identity; refusing signature")
    signer = pathlib.Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0/apksigner"
    with tempfile.TemporaryDirectory() as tmp:
        private, public = pathlib.Path(tmp)/"key", pathlib.Path(tmp)/"cert"
        private.write_bytes(key.private_bytes(ser.Encoding.DER, ser.PrivateFormat.PKCS8, ser.NoEncryption()))
        public.write_bytes(cert.public_bytes(ser.Encoding.DER))
        subprocess.run([signer,"sign","--key",private,"--cert",public,"--out",dest,source],check=True)
    report = subprocess.check_output([signer,"verify","--print-certs",dest],text=True)
    if "certificate SHA-256 digest: "+fingerprint not in report:
        raise SystemExit("Signature mismatch")
    print(fingerprint)
