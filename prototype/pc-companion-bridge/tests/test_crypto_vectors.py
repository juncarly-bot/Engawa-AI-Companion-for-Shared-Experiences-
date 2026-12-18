#!/usr/bin/env python3
"""Deterministic crypto self-tests for the Python reference implementation.

Checks RFC 5869 HKDF-SHA256 test vector 1, SHA-256, AES-256-GCM framing round-trip,
tamper/replay rejection and base64url canonicalisation. Run with the project venv:
  python tests/test_crypto_vectors.py
"""
from __future__ import annotations
import json, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "clients"))
import receiver_client as rc  # type: ignore


def hmac_sha256(key: bytes, msg: bytes) -> bytes:
    import hashlib, hmac
    return hmac.new(key, msg, hashlib.sha256).digest()


def main() -> int:
    results = {}

    # RFC 5869 Appendix A.1 (SHA-256, 22-byte IKM, 13-byte salt, 10-byte info, 42-byte OKM)
    ikm = bytes.fromhex("0b" * 22)
    salt = bytes.fromhex("000102030405060708090a0b0c")
    info = bytes.fromhex("f0f1f2f3f4f5f6f7f8f9")
    prk = rc.hkdf_extract(ikm, salt)
    assert prk.hex() == "077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5", prk.hex()
    # Expand 42 bytes using the same HMAC construction as HKDF-Expand
    t1 = hmac_sha256(prk, info + b"\x01")
    t2 = hmac_sha256(prk, t1 + info + b"\x02")
    okm = t1 + t2[:10]
    assert okm.hex() == "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.hex()
    results["rfc5869_test_case_1"] = "pass"
    assert rc.hkdf_expand32(prk, info).hex() == t1.hex()

    # SHA-256 + base64url
    assert rc.sha256(b"abc").hex() == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    for n in (0, 1, 2, 3, 16, 31, 32, 33, 255):
        data = bytes(range(256))[:n]
        assert rc.b64u_decode(rc.b64u_encode(data)) == data
    assert "=" not in rc.b64u_encode(b"\xfb\xff")
    results["base64url_roundtrip"] = "pass"

    # AES-256-GCM framing round-trip, sequence advance, tamper + replay rejection
    key_c2s = bytes(range(32))
    key_s2c = bytes(range(32, 64))
    sender = rc.SecureCodec(key_c2s, "c2s")
    receiver = rc.SecureCodec(key_c2s, "c2s")
    f0 = sender.seal(rc.FRAME_JSON, b'{"type":"ping","t0":1}')
    f1 = sender.seal(rc.FRAME_BINARY, b"\x00\x01\x02payload")
    ft0, p0 = receiver.open(f0)
    ft1, p1 = receiver.open(f1)
    assert ft0 == rc.FRAME_JSON and json.loads(p0)["t0"] == 1
    assert ft1 == rc.FRAME_BINARY and p1 == b"\x00\x01\x02payload"

    # Replay of frame 0 now fails (receiver expects seq 2)
    replay_rejected = False
    try:
        receiver.open(f0)
    except rc.BridgeError as exc:
        replay_rejected = exc.code == "decrypt_failed"
    assert replay_rejected
    # Tampered ciphertext/tag fails and does not advance recv_seq
    tampered = bytearray(sender.seal(rc.FRAME_JSON, b"hello"))
    tampered[-1] ^= 0x01
    tamper_rejected = False
    before_seq = receiver.recv_seq
    try:
        receiver.open(bytes(tampered))
    except rc.BridgeError as exc:
        tamper_rejected = exc.code == "decrypt_failed"
    assert tamper_rejected and receiver.recv_seq == before_seq
    # Wrong direction key fails
    wrong_dir_sender = rc.SecureCodec(key_s2c, "s2c")
    wrong_rejected = False
    try:
        receiver.open(wrong_dir_sender.seal(rc.FRAME_JSON, b"hello"))
    except rc.BridgeError:
        wrong_rejected = True
    assert wrong_rejected
    results["aes_gcm_roundtrip_tamper_replay_direction"] = "pass"

    print(json.dumps({"passed": True, "tests": results}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
