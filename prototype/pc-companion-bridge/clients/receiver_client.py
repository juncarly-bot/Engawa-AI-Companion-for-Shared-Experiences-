#!/usr/bin/env python3
"""Engawa PC Bridge v1 — independent receiving test client (Android-compatible protocol).

Implements the same handshake/encryption as the C# bridge, independently in Python:
  P-256 ECDH, HKDF-SHA256, HMAC-SHA256 proofs, AES-256-GCM per-direction counters.
This is a protocol/test receiver, NOT an Android APK. Real Android device connectivity
was not available in the verification environment; see docs/ANDROID_PORTING.md.

Usage:
  python receiver_client.py pair --invite invite.json --state client_state.json \
      --out events.jsonl --duration 15 --summary summary.json
  python receiver_client.py reconnect --state client_state.json --out events.jsonl --duration 15
  python receiver_client.py vector      # deterministic crypto self-check

Security:
  * state JSON holds the client reconnect token — keep it out of git/logs.
  * Raw images/events are written only when --out / --save-media are explicitly given.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import os
import re
import socket
import struct
import sys
import threading
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Optional

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

PROTOCOL_VERSION = 1
PROTOCOL_LABEL = "engawa-bridge-v1"
FRAME_JSON = 1
FRAME_BINARY = 2
MAX_CLEAR_FRAME = 16 * 1024
MAX_SECURE_FRAME = 512 * 1024 + 16
DEFAULT_SCHEMA = Path(__file__).resolve().parent.parent / "protocol" / "EVENT_SCHEMA.json"


# ----------------------------------------------------------------------------- helpers

def b64u_encode(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def b64u_decode(text: str) -> bytes:
    if not isinstance(text, str):
        raise ValueError("base64url value must be a string")
    pad = "=" * ((4 - len(text) % 4) % 4)
    return base64.urlsafe_b64decode(text + pad)


def now_ms() -> int:
    return int(time.time() * 1000)


def sha256(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def hmac_sha256(key: bytes, data: bytes) -> bytes:
    return hmac.new(key, data, hashlib.sha256).digest()


def hkdf_extract(ikm: bytes, salt: bytes) -> bytes:
    return hmac_sha256(salt if salt else b"\x00" * 32, ikm)


def hkdf_expand32(prk: bytes, info: bytes) -> bytes:
    return hmac_sha256(prk, info + b"\x01")


class BridgeError(Exception):
    def __init__(self, code: str, message: str = ""):
        super().__init__(f"{code}: {message}" if message else code)
        self.code = code
        self.message = message


class CloseCode:
    pass


# ----------------------------------------------------------------------------- crypto

@dataclass
class HandshakeMaterial:
    mode: str
    ref_id: str
    client_nonce_b64: str
    client_eph_b64: str
    server_nonce_b64: str
    server_eph_b64: str
    connection_id: str
    transcript_hash: bytes
    prk: bytes
    hs_c2s: bytes
    hs_s2c: bytes
    auth_context: str


def build_transcript(mode: str, ref_id: str, client_nonce_b64: str, client_eph_b64: str,
                     server_nonce_b64: str, server_eph_b64: str, connection_id: str) -> bytes:
    text = f"{PROTOCOL_LABEL}|{PROTOCOL_VERSION}|{mode}|{ref_id}|{client_nonce_b64}|{client_eph_b64}|{server_nonce_b64}|{server_eph_b64}|{connection_id}"
    return sha256(text.encode("utf-8"))


def derive_handshake(private_key: ec.EllipticCurvePrivateKey, client_nonce: bytes,
                     challenge: dict[str, Any], mode: str, ref_id: str, client_eph_b64: str) -> HandshakeMaterial:
    server_eph_b64 = challenge["server_eph"]
    server_nonce_b64 = challenge["server_nonce"]
    server_nonce = b64u_decode(server_nonce_b64)
    if len(server_nonce) != 16:
        raise BridgeError("invalid_challenge", "server nonce length")
    peer_pub = serialization.load_der_public_key(b64u_decode(server_eph_b64))
    if not isinstance(peer_pub, ec.EllipticCurvePublicKey) or not isinstance(peer_pub.curve, ec.SECP256R1):
        raise BridgeError("invalid_challenge", "server key curve")
    shared = private_key.exchange(ec.ECDH(), peer_pub)
    client_nonce_b64 = b64u_encode(client_nonce)
    th = build_transcript(mode, ref_id, client_nonce_b64, client_eph_b64, server_nonce_b64, server_eph_b64, challenge["connection_id"])
    salt = client_nonce + server_nonce
    prk = hkdf_extract(shared, salt)
    hs_c2s = hkdf_expand32(prk, f"{PROTOCOL_LABEL}|hs|c2s|".encode() + th)
    hs_s2c = hkdf_expand32(prk, f"{PROTOCOL_LABEL}|hs|s2c|".encode() + th)
    auth_context = f"{PROTOCOL_LABEL}|auth|{mode}|{ref_id}|{th.hex()}"
    return HandshakeMaterial(mode, ref_id, client_nonce_b64, client_eph_b64, server_nonce_b64, server_eph_b64,
                             challenge["connection_id"], th, prk, hs_c2s, hs_s2c, auth_context)


def compute_proof(secret: bytes, auth_context: str, server: bool) -> bytes:
    return hmac_sha256(secret, (auth_context + ("|server" if server else "|client")).encode())


def build_session_key(prk: bytes, transcript_hash: bytes, client_proof: bytes, server_proof: bytes, c2s: bool) -> bytes:
    binding = sha256(client_proof + server_proof)
    label = f"{PROTOCOL_LABEL}|session|{'c2s' if c2s else 's2c'}|".encode()
    return hkdf_expand32(prk, label + transcript_hash + binding)


class SecureCodec:
    """AES-256-GCM frames with implicit per-direction sequence counters."""

    def __init__(self, key: bytes, direction: str):
        if len(key) != 32:
            raise ValueError("key must be 32 bytes")
        self._key = key
        self._direction = direction
        self._aes = AESGCM(key)
        self.send_seq = 0
        self.recv_seq = 0

    def seal(self, frame_type: int, payload: bytes) -> bytes:
        if 1 + len(payload) > 512 * 1024:
            raise BridgeError("frame_too_large", "outgoing plaintext too large")
        seq = self.send_seq
        nonce = b"\x00\x00\x00\x00" + struct.pack(">Q", seq)
        aad = f"{PROTOCOL_LABEL}|{self._direction}|{seq}".encode("ascii")
        wire = self._aes.encrypt(nonce, bytes([frame_type]) + payload, aad)
        self.send_seq += 1
        return wire

    def open(self, wire: bytes) -> tuple[int, bytes]:
        seq = self.recv_seq
        nonce = b"\x00\x00\x00\x00" + struct.pack(">Q", seq)
        aad = f"{PROTOCOL_LABEL}|{self._direction}|{seq}".encode("ascii")
        try:
            plain = self._aes.decrypt(nonce, wire, aad)
        except InvalidTag as exc:
            raise BridgeError("decrypt_failed", "frame authentication failed (tampered/replayed/wrong key)") from exc
        if len(plain) < 1:
            raise BridgeError("frame_invalid", "empty plaintext")
        self.recv_seq += 1
        return plain[0], plain[1:]


# ----------------------------------------------------------------------------- schema

class SchemaChecker:
    def __init__(self, schema_path: Optional[Path]):
        self.validator = None
        self.schema_error: Optional[str] = None
        if schema_path and Path(schema_path).exists():
            try:
                import jsonschema  # type: ignore
                schema = json.loads(Path(schema_path).read_text(encoding="utf-8"))
                self.validator = jsonschema.Draft202012Validator(schema)
            except Exception as exc:  # jsonschema missing or bad schema
                self.schema_error = f"{type(exc).__name__}: {exc}"

    def validate(self, event: dict[str, Any]) -> Optional[str]:
        if self.validator is not None:
            errors = sorted(self.validator.iter_errors(event), key=lambda e: list(e.path))
            if errors:
                e = errors[0]
                return f"{'/'.join(map(str, e.path)) or '<root>'}: {e.message[:200]}"
            return None
        # Minimal manual fallback (subset; jsonschema is recommended in requirements.txt)
        req = ["event_id", "session_id", "event_type", "media_ms", "available_ms", "source", "confidence",
               "entity_ids", "attributes", "evidence_ids", "expires_at", "model_version", "state"]
        for k in req:
            if k not in event:
                return f"missing {k}"
        allowed = set(req) | {"supersedes_event_id", "state_reason"}
        extra = set(event) - allowed
        if extra:
            return f"unexpected envelope field(s): {sorted(extra)}"
        if not isinstance(event["confidence"], (int, float)) or not 0 <= event["confidence"] <= 1:
            return "confidence out of range"
        if event["available_ms"] < event["media_ms"]:
            return "available_ms < media_ms"
        return None


# ----------------------------------------------------------------------------- client

@dataclass
class ClientStats:
    events_received: int = 0
    unique_events: int = 0
    duplicates_suppressed: int = 0
    manual_or_other_events: int = 0
    images_received: int = 0
    images_saved: int = 0
    images_discarded: int = 0
    image_hash_mismatches: int = 0
    schema_errors: list[str] = field(default_factory=list)
    protocol_errors: list[str] = field(default_factory=list)
    rtts_ms: list[float] = field(default_factory=list)
    offsets_server_minus_client_ms: list[float] = field(default_factory=list)
    bytes_received_raw: int = 0
    bytes_received_payload: int = 0
    bytes_sent_raw: int = 0
    bytes_sent_payload: int = 0
    event_type_counts: dict[str, int] = field(default_factory=dict)
    capture_states: list[str] = field(default_factory=list)
    pings_sent: int = 0
    pongs_received_for_pings: int = 0
    server_pings_answered: int = 0
    replay_duplicates: int = 0


class BridgeClient:
    def __init__(self, host: str, port: int, *, schema_path: Optional[Path] = DEFAULT_SCHEMA,
                 save_media_dir: Optional[Path] = None, out_path: Optional[Path] = None,
                 ping_interval: float = 1.0, on_event: Optional[Callable[[dict[str, Any]], None]] = None,
                 log: Optional[Callable[[str], None]] = None, name: str = "Python test receiver (Android-compatible)",
                 auto_ack: bool = True):
        self.host = host
        self.auto_ack = auto_ack
        self.port = int(port)
        self.schema = SchemaChecker(schema_path)
        self.save_media_dir = Path(save_media_dir) if save_media_dir else None
        self.out_path = Path(out_path) if out_path else None
        self.ping_interval = float(ping_interval)
        self.on_event = on_event
        self._log_fn = log
        self.client_name = name
        self.stats = ClientStats()
        self.session_open: Optional[dict[str, Any]] = None
        self.latest_metrics: Optional[dict[str, Any]] = None
        self.capture_state: Optional[str] = None
        self.client_id: Optional[str] = None
        self.token: Optional[str] = None
        self.connected_at: Optional[float] = None

        self._sock: Optional[socket.socket] = None
        self._send_codec: Optional[SecureCodec] = None
        self._recv_codec: Optional[SecureCodec] = None
        self._send_lock = threading.Lock()
        self._stop = threading.Event()
        self.disconnected = threading.Event()
        self._reader: Optional[threading.Thread] = None
        self._pinger: Optional[threading.Thread] = None
        self._closed = False
        self._closing = False
        self._out_fp = None
        self._state_path: Optional[Path] = None
        self._seen_event_ids: set[str] = set()
        self._dedup_expiry: dict[str, float] = {}
        self._last_ack_seq = 0
        self._ping_t0s: dict[int, float] = {}
        self._media_headers: list[dict[str, Any]] = []

    # ----- low-level IO -----
    def _log(self, message: str) -> None:
        if self._log_fn:
            try:
                self._log_fn(message)
            except Exception:
                pass

    def _recv_exact(self, n: int) -> bytes:
        assert self._sock is not None
        buf = bytearray()
        while len(buf) < n:
            chunk = self._sock.recv(n - len(buf))
            if not chunk:
                raise EOFError("connection closed")
            buf.extend(chunk)
        return bytes(buf)

    def _read_raw_frame(self, max_bytes: int) -> bytes:
        header = self._recv_exact(4)
        (length,) = struct.unpack(">I", header)
        if length == 0 or length > max_bytes:
            raise BridgeError("frame_too_large", f"frame length {length} exceeds {max_bytes}")
        body = self._recv_exact(length)
        self.stats.bytes_received_raw += 4 + length
        return body

    def _write_raw_frame(self, body: bytes) -> None:
        assert self._sock is not None
        self._sock.sendall(struct.pack(">I", len(body)) + body)
        self.stats.bytes_sent_raw += 4 + len(body)

    def _send_clear_json(self, obj: dict[str, Any]) -> None:
        body = json.dumps(obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        if len(body) > MAX_CLEAR_FRAME:
            raise BridgeError("frame_too_large", "clear handshake frame too large")
        self._write_raw_frame(body)

    def _read_clear_json(self) -> dict[str, Any]:
        body = self._read_raw_frame(MAX_CLEAR_FRAME)
        self.stats.bytes_received_payload += len(body)
        try:
            obj = json.loads(body.decode("utf-8"))
        except Exception as exc:
            raise BridgeError("invalid_json", "clear frame not JSON") from exc
        if not isinstance(obj, dict):
            raise BridgeError("invalid_json", "object expected")
        return obj

    def _send_secure(self, frame_type: int, payload: bytes, codec: Optional[SecureCodec] = None) -> None:
        c = codec or self._send_codec
        if c is None:
            raise BridgeError("not_connected", "no send codec")
        with self._send_lock:
            wire = c.seal(frame_type, payload)
            self._write_raw_frame(wire)
            self.stats.bytes_sent_payload += 1 + len(payload)

    def _send_json(self, obj: dict[str, Any], codec: Optional[SecureCodec] = None) -> None:
        body = json.dumps(obj, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        self._send_secure(FRAME_JSON, body, codec)

    def _read_secure(self) -> tuple[int, bytes]:
        if self._recv_codec is None:
            raise BridgeError("not_connected", "no receive codec")
        wire = self._read_raw_frame(MAX_SECURE_FRAME)
        frame_type, payload = self._recv_codec.open(wire)
        self.stats.bytes_received_payload += 1 + len(payload)
        return frame_type, payload

    # ----- handshake -----
    def _handshake(self, mode: str, ref_id: str, secret: bytes, host: str, port: int, client_name: str,
                   last_ack_seq: int = 0, timeout: float = 12.0) -> dict[str, Any]:
        self._sock = socket.create_connection((host, port), timeout=timeout)
        self._sock.settimeout(timeout)
        try:
            self._sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass

        private_key = ec.generate_private_key(ec.SECP256R1())
        client_eph_b64 = b64u_encode(private_key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))
        client_nonce = os.urandom(16)
        client_nonce_b64 = b64u_encode(client_nonce)
        hello: dict[str, Any] = {
            "type": "hello", "v": PROTOCOL_VERSION, "mode": mode, "client_nonce": client_nonce_b64,
            "client_eph": client_eph_b64, "client_name": client_name,
        }
        if mode == "pair":
            hello["pairing_id"] = ref_id
        else:
            hello["client_id"] = ref_id
        self._send_clear_json(hello)

        challenge = self._read_clear_json()
        if challenge.get("type") == "error":
            raise BridgeError(str(challenge.get("code", "server_error")), str(challenge.get("message", "")))
        if challenge.get("type") != "challenge" or challenge.get("v") != PROTOCOL_VERSION:
            raise BridgeError("invalid_challenge", "unexpected handshake message")
        for key in ("connection_id", "server_nonce", "server_eph"):
            if not isinstance(challenge.get(key), str) or not challenge[key]:
                raise BridgeError("invalid_challenge", f"missing {key}")
        if len(challenge["connection_id"]) > 128 or len(challenge["server_eph"]) > 1024:
            raise BridgeError("invalid_challenge", "oversized field")
        self.server_name = challenge.get("server_name", "Engawa PC")

        mat = derive_handshake(private_key, client_nonce, challenge, mode, ref_id, client_eph_b64)
        hs_send = SecureCodec(mat.hs_c2s, "c2s")
        hs_recv = SecureCodec(mat.hs_s2c, "s2c")
        client_proof = compute_proof(secret, mat.auth_context, server=False)
        auth_msg = {"type": "auth", "v": PROTOCOL_VERSION, "client_name": client_name,
                    "client_proof": b64u_encode(client_proof), "last_ack_seq": int(last_ack_seq)}
        self._send_json(auth_msg, hs_send)

        frame_type, payload = self._read_secure_with(hs_recv)
        if frame_type != FRAME_JSON:
            raise BridgeError("invalid_auth_result", "non-JSON auth result")
        result = json.loads(payload.decode("utf-8"))
        if not result.get("ok"):
            code = str(result.get("error", "auth_failed"))
            raise BridgeError(code, "server rejected authentication")
        expected_server_proof = compute_proof(secret, mat.auth_context, server=True)
        try:
            got_server_proof = b64u_decode(str(result.get("server_proof", "")))
        except Exception as exc:
            raise BridgeError("server_proof_missing", "server proof not decodable") from exc
        if not hmac.compare_digest(expected_server_proof, got_server_proof):
            raise BridgeError("server_proof_mismatch", "server failed mutual-authentication check")
        self.client_id = str(result.get("client_id", ""))
        if not self.client_id:
            raise BridgeError("invalid_auth_result", "missing client_id")

        sess_c2s = build_session_key(mat.prk, mat.transcript_hash, client_proof, expected_server_proof, c2s=True)
        sess_s2c = build_session_key(mat.prk, mat.transcript_hash, client_proof, expected_server_proof, c2s=False)
        self._send_codec = SecureCodec(sess_c2s, "c2s")
        self._recv_codec = SecureCodec(sess_s2c, "s2c")
        self._sock.settimeout(None)
        self.connected_at = time.time()

        ft, pl = self._read_secure()
        if ft != FRAME_JSON:
            raise BridgeError("invalid_session_open", "binary frame before session_open")
        opening = json.loads(pl.decode("utf-8"))
        if opening.get("type") != "session_open" or opening.get("v") != PROTOCOL_VERSION:
            raise BridgeError("invalid_session_open", "unexpected first session frame")
        self.session_open = opening
        self._handshake_result = result
        return opening

    def _read_secure_with(self, codec: SecureCodec) -> tuple[int, bytes]:
        wire = self._read_raw_frame(MAX_SECURE_FRAME)
        ft, payload = codec.open(wire)
        self.stats.bytes_received_payload += 1 + len(payload)
        return ft, payload

    def connect_pair(self, invite: dict[str, Any], *, state_path: Optional[Path] = None,
                     client_name: Optional[str] = None, last_ack_seq: int = 0) -> dict[str, Any]:
        if invite.get("kind") != "engawa-pc-bridge-invite" or invite.get("v") != PROTOCOL_VERSION:
            raise BridgeError("invalid_invite", "not a v1 pairing invite")
        host, port = str(invite["host"]), int(invite["port"])
        secret = b64u_decode(str(invite["pairing_secret"]))
        if len(secret) != 32:
            raise BridgeError("invalid_invite", "pairing_secret must be 32 bytes")
        name = client_name or self.client_name
        opening = self._handshake("pair", str(invite["pairing_id"]), secret, host, port, name, last_ack_seq=last_ack_seq)
        result = self._handshake_result
        token = result.get("token")
        if not isinstance(token, str) or len(b64u_decode(token)) != 32:
            raise BridgeError("invalid_auth_result", "pairing did not return a token")
        self.token = token
        self.token_hex_sha256 = hashlib.sha256(b64u_decode(token)).hexdigest()
        self.host, self.port = host, port
        self.client_name = name
        if state_path:
            self.save_state(state_path)
        self._start_threads()
        return opening

    def connect_reconnect(self, state: dict[str, Any], *, last_ack_seq: int = 0) -> dict[str, Any]:
        host, port = str(state["host"]), int(state["port"])
        token_b64 = str(state["token"])
        secret = b64u_decode(token_b64)
        if len(secret) != 32:
            raise BridgeError("invalid_state", "token must be 32 bytes")
        self.token = token_b64
        self.host, self.port = host, port
        self.client_name = str(state.get("client_name", self.client_name))
        self._handshake_last_ack = last_ack_seq
        opening = self._handshake("reconnect", str(state["client_id"]), secret, host, port, self.client_name, last_ack_seq=last_ack_seq)
        if self.client_id != state["client_id"]:
            raise BridgeError("client_id_mismatch", "server returned a different client_id")
        self._start_threads()
        return opening

    def save_state(self, path: Path) -> None:
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        state = {
            "version": 1,
            "client_id": self.client_id,
            "token": self.token,
            "client_name": self.client_name,
            "host": self.host,
            "port": self.port,
            "created_at_ms": now_ms(),
            "warning": "Client reconnect secret. Keep private; do not commit. Android port should store this in Keystore-backed storage.",
        }
        tmp = path.with_suffix(path.suffix + ".tmp")
        tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")
        os.replace(tmp, path)

    def _start_threads(self) -> None:
        self._stop.clear()
        self.disconnected.clear()
        if self.out_path:
            self.out_path.parent.mkdir(parents=True, exist_ok=True)
            self._out_fp = open(self.out_path, "a", encoding="utf-8")
        self._reader = threading.Thread(target=self._reader_loop, name="bridge-reader", daemon=True)
        self._pinger = threading.Thread(target=self._ping_loop, name="bridge-pinger", daemon=True)
        self._reader.start()
        self._pinger.start()

    # ----- session threads -----
    def _ping_loop(self) -> None:
        while not self._stop.wait(self.ping_interval):
            try:
                self.ping_once()
            except Exception:
                break

    def ping_once(self) -> None:
        t0 = now_ms()
        self._ping_t0s[t0] = time.perf_counter()
        if len(self._ping_t0s) > 32:
            # drop oldest
            for k in sorted(self._ping_t0s)[:-16]:
                self._ping_t0s.pop(k, None)
        self._send_json({"type": "ping", "t0": t0})
        self.stats.pings_sent += 1

    def _reader_loop(self) -> None:
        try:
            while not self._stop.is_set():
                ft, payload = self._read_secure()
                if ft == FRAME_JSON:
                    try:
                        msg = json.loads(payload.decode("utf-8"))
                    except Exception as exc:
                        self.stats.protocol_errors.append(f"bad json from server: {exc}")
                        continue
                    if isinstance(msg, dict):
                        self._handle_message(msg)
                elif ft == FRAME_BINARY:
                    self._handle_binary(payload)
                else:
                    self.stats.protocol_errors.append(f"unknown frame type {ft}")
        except EOFError:
            pass
        except (OSError, ValueError) as exc:
            if not self._stop.is_set() and not self._closing:
                self.stats.protocol_errors.append(f"{type(exc).__name__}: {exc}")
        except BridgeError as exc:
            if not self._stop.is_set() and not self._closing:
                self.stats.protocol_errors.append(f"{exc.code}: {exc.message}")
        finally:
            self.disconnected.set()

    def _handle_message(self, msg: dict[str, Any]) -> None:
        mtype = msg.get("type")
        if mtype == "event":
            self._handle_event(msg)
        elif mtype == "pong":
            self._handle_pong(msg)
        elif mtype == "ping":
            t0 = msg.get("t0")
            if isinstance(t0, (int, float)):
                t1 = now_ms()
                try:
                    self._send_json({"type": "pong", "t0": int(t0), "t1": t1, "t2": now_ms()})
                    self.stats.server_pings_answered += 1
                except Exception:
                    pass
        elif mtype == "capture_state":
            state = str(msg.get("state", ""))
            self.capture_state = state
            self.stats.capture_states.append(state)
        elif mtype == "metrics":
            self.latest_metrics = msg
        elif mtype == "session_open":
            self.session_open = msg
        elif mtype == "error":
            self.stats.protocol_errors.append(f"server error: {msg.get('code')}: {msg.get('message')}")
        elif mtype == "bye":
            self._log(f"server bye: {msg.get('reason')}")

    def _handle_pong(self, msg: dict[str, Any]) -> None:
        t0 = msg.get("t0")
        t1, t2 = msg.get("t1"), msg.get("t2")
        if not all(isinstance(v, (int, float)) for v in (t0, t1, t2)):
            return
        t3 = now_ms()
        t0f = float(t0)  # type: ignore[arg-type]
        if t0f not in self._ping_t0s:
            return
        self._ping_t0s.pop(t0f, None)
        t1f, t2f = float(t1), float(t2)  # type: ignore[arg-type]
        rtt = (t3 - t0f) - (t2f - t1f)
        if rtt < -1:
            return
        rtt = max(0.0, rtt)
        offset_server_minus_client = ((t1f - t0f) + (t2f - t3)) / 2.0
        self.stats.rtts_ms.append(rtt)
        self.stats.offsets_server_minus_client_ms.append(offset_server_minus_client)
        self.stats.pongs_received_for_pings += 1

    def _handle_event(self, msg: dict[str, Any]) -> None:
        self.stats.events_received += 1
        seq = msg.get("seq")
        evt = msg.get("event")
        if not isinstance(seq, int) or not isinstance(evt, dict):
            self.stats.protocol_errors.append("malformed event frame")
            return
        # Schema validation (EVENT_SCHEMA.json / common-event-v1)
        err = self.schema.validate(evt)
        if err:
            if len(self.stats.schema_errors) < 50:
                self.stats.schema_errors.append(f"{evt.get('event_id', '?')}: {err}")
        # Deduplication: event_id + opaque dedup_key with TTL measured locally on receipt
        event_id = evt.get("event_id")
        attrs = evt.get("attributes") if isinstance(evt.get("attributes"), dict) else {}
        dedup_key = attrs.get("dedup_key") if isinstance(attrs, dict) else None
        ttl_ms = attrs.get("dedup_ttl_ms", 3000) if isinstance(attrs, dict) else 3000
        ttl_ms = float(ttl_ms) if isinstance(ttl_ms, (int, float)) and 0 <= ttl_ms <= 600000 else 3000.0
        local_now = time.monotonic() * 1000.0
        is_dup = False
        if isinstance(event_id, str) and event_id in self._seen_event_ids:
            is_dup = True
        elif isinstance(dedup_key, str) and dedup_key:
            expiry = self._dedup_expiry.get(dedup_key)
            if expiry is not None and expiry > local_now:
                is_dup = True
        if is_dup:
            self.stats.duplicates_suppressed += 1
            self.stats.replay_duplicates += 1
        else:
            if isinstance(event_id, str):
                self._seen_event_ids.add(event_id)
                if len(self._seen_event_ids) > 20000:
                    # keep bounded
                    self._seen_event_ids = set(list(self._seen_event_ids)[-10000:])
            if isinstance(dedup_key, str) and dedup_key:
                nowl = time.monotonic() * 1000.0
                if len(self._dedup_expiry) > 4000:
                    self._dedup_expiry = {k: v for k, v in self._dedup_expiry.items() if v > nowl}
                self._dedup_expiry[dedup_key] = nowl + ttl_ms
            self.stats.unique_events += 1
            etype = str(evt.get("event_type", ""))
            self.stats.event_type_counts[etype] = self.stats.event_type_counts.get(etype, 0) + 1
            if self._out_fp:
                self._out_fp.write(json.dumps(evt, ensure_ascii=False, separators=(",", ":")) + "\n")
                self._out_fp.flush()
            if self.on_event:
                try:
                    self.on_event(evt)
                except Exception as exc:
                    self._log(f"on_event callback error: {type(exc).__name__}")
        self._last_ack_seq = max(self._last_ack_seq, seq)
        if self.auto_ack:
            try:
                self._send_json({"type": "ack", "last_seq": self._last_ack_seq})
            except Exception:
                pass

    def _handle_binary(self, payload: bytes) -> None:
        try:
            if len(payload) < 4:
                raise ValueError("short binary payload")
            (hlen,) = struct.unpack(">I", payload[:4])
            if hlen > 4096 or 4 + hlen > len(payload):
                raise ValueError("bad header length")
            header = json.loads(payload[4:4 + hlen].decode("utf-8"))
            data = payload[4 + hlen:]
            if not isinstance(header, dict) or header.get("kind") != "media_frame":
                raise ValueError("unexpected binary header")
            if header.get("mime") != "image/jpeg":
                raise ValueError("unexpected mime")
            if int(header.get("bytes", -1)) != len(data):
                raise ValueError("byte length mismatch")
            digest = hashlib.sha256(data).hexdigest()
            if digest != header.get("sha256"):
                self.stats.image_hash_mismatches += 1
                raise ValueError("sha256 mismatch")
            if not data.startswith(b"\xff\xd8"):
                raise ValueError("not JPEG data")
            self.stats.images_received += 1
            if len(self._media_headers) < 200:
                self._media_headers.append({"header": header, "length": len(data), "sha256_ok": True})
            if self.save_media_dir:
                self.save_media_dir.mkdir(parents=True, exist_ok=True)
                safe_id = re.sub(r"[^A-Za-z0-9_.-]", "_", str(header.get("frame_id", "frame")))[:80]
                (self.save_media_dir / f"{safe_id}.jpg").write_bytes(data)
                self.stats.images_saved += 1
            else:
                self.stats.images_discarded += 1
        except Exception as exc:
            self.stats.protocol_errors.append(f"binary frame rejected: {exc}")
            self.stats.image_hash_mismatches += 0  # keep separate counter for actual hash mismatches

    # ----- public actions -----
    def send_ack(self, last_seq: int) -> None:
        self._last_ack_seq = max(self._last_ack_seq, int(last_seq))
        self._send_json({"type": "ack", "last_seq": self._last_ack_seq})

    def send_control(self, action: str) -> None:
        self._send_json({"type": "control", "action": action})

    def request_frame(self) -> None:
        self.send_control("request_frame")

    def wait_for_state(self, predicate: Callable[[Optional[str]], bool], timeout: float) -> bool:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if predicate(self.capture_state):
                return True
            time.sleep(0.05)
        return predicate(self.capture_state)

    def abort(self) -> None:
        """Abrupt disconnect (simulates network loss / process kill on the phone)."""
        self._stop.set()
        sock = self._sock
        if sock is not None:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                sock.close()
            except OSError:
                pass
        self._join_threads()
        self._close_out()

    def close(self, graceful: bool = True) -> None:
        if self._closed:
            return
        self._closed = True
        self._closing = True
        if graceful and self._sock is not None and self._send_codec is not None and not self._stop.is_set():
            try:
                self._send_json({"type": "goodbye"})
                time.sleep(0.03)
            except Exception:
                pass
        self._stop.set()
        sock = self._sock
        if sock is not None:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                sock.close()
            except OSError:
                pass
        self._join_threads()
        self._close_out()

    def _join_threads(self) -> None:
        current = threading.current_thread()
        for t in (self._reader, self._pinger):
            if t is not None and t is not current and t.is_alive():
                t.join(timeout=2.0)

    def _close_out(self) -> None:
        if self._out_fp is not None:
            try:
                self._out_fp.close()
            except Exception:
                pass
            self._out_fp = None

    def summary(self) -> dict[str, Any]:
        rtts = sorted(self.stats.rtts_ms)
        offsets = sorted(self.stats.offsets_server_minus_client_ms)
        def stats(vals: list[float]) -> dict[str, Any]:
            if not vals:
                return {"count": 0, "avg": None, "min": None, "max": None, "p95": None}
            idx = min(len(vals) - 1, max(0, int(-(-0.95 * len(vals) // 1)) - 1))
            return {"count": len(vals), "avg": round(sum(vals) / len(vals), 3), "min": round(vals[0], 3),
                    "max": round(vals[-1], 3), "p95": round(vals[idx], 3)}
        duration = round(time.time() - self.connected_at, 3) if self.connected_at else 0.0
        return {
            "transport": PROTOCOL_LABEL,
            "client_id": self.client_id,
            "server_name": self.session_open.get("server_name") if self.session_open else None,
            "features": self.session_open.get("features") if self.session_open else None,
            "duration_s": duration,
            "events_received": self.stats.events_received,
            "unique_events": self.stats.unique_events,
            "duplicates_suppressed": self.stats.duplicates_suppressed,
            "event_type_counts": self.stats.event_type_counts,
            "schema_errors_count": len(self.stats.schema_errors),
            "schema_errors": self.stats.schema_errors[:10],
            "protocol_errors_count": len(self.stats.protocol_errors),
            "protocol_errors": self.stats.protocol_errors[:10],
            "images_received": self.stats.images_received,
            "images_saved": self.stats.images_saved,
            "images_discarded": self.stats.images_discarded,
            "image_hash_mismatches": self.stats.image_hash_mismatches,
            "rtt_ms": stats(rtts),
            "clock_offset_server_minus_client_ms": stats(offsets),
            "pings_sent": self.stats.pings_sent,
            "pongs_received": self.stats.pongs_received_for_pings,
            "server_pings_answered": self.stats.server_pings_answered,
            "bytes_received_raw": self.stats.bytes_received_raw,
            "bytes_received_payload": self.stats.bytes_received_payload,
            "bytes_sent_raw": self.stats.bytes_sent_raw,
            "bytes_sent_payload": self.stats.bytes_sent_payload,
            "capture_states": self.stats.capture_states,
            "final_capture_state": self.capture_state,
            "latest_metrics": self.latest_metrics,
            "last_ack_seq": self._last_ack_seq,
        }


# ----------------------------------------------------------------------------- CLI

def _crypto_vector() -> dict[str, Any]:
    """Deterministic self-check against RFC 5869-style HKDF and the C#/Python shared construction."""
    ikm = bytes(range(32))
    salt = bytes(range(32, 48))
    info = b"engawa-bridge-v1|vector"
    prk = hkdf_extract(ikm, salt)
    out = hkdf_expand32(prk, info)
    return {"hkdf_prk_hex": prk.hex(), "hkdf_out32_hex": out.hex(), "sha256_abc": sha256(b"abc").hex()}


def run_cli(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Engawa PC Companion Bridge independent test receiver")
    sub = parser.add_subparsers(dest="cmd", required=True)

    def add_common(p: argparse.ArgumentParser) -> None:
        p.add_argument("--out", type=Path, default=None, help="Write unique events JSONL (opt-in)")
        p.add_argument("--schema", type=Path, default=DEFAULT_SCHEMA, help="EVENT_SCHEMA.json path")
        p.add_argument("--summary", type=Path, default=None, help="Write summary JSON")
        p.add_argument("--duration", type=float, default=10.0, help="Seconds to listen after session_open (0 = until EOF)")
        p.add_argument("--ping-interval", type=float, default=1.0)
        p.add_argument("--save-media", type=Path, default=None, help="Opt-in: save received JPEG frames to this directory (default: discard)")
        p.add_argument("--name", default="Python test receiver (Android-compatible)")
        p.add_argument("--last-ack-seq", type=int, default=0)
        p.add_argument("--quiet", action="store_true")

    p_pair = sub.add_parser("pair", help="Pair with a one-time invite and listen")
    p_pair.add_argument("--invite", type=Path, required=True)
    p_pair.add_argument("--state", type=Path, required=True)
    add_common(p_pair)

    p_rec = sub.add_parser("reconnect", help="Reconnect using a saved client state")
    p_rec.add_argument("--state", type=Path, required=True)
    add_common(p_rec)

    sub.add_parser("vector", help="Print deterministic crypto self-check values")

    args = parser.parse_args(argv)
    if args.cmd == "vector":
        print(json.dumps(_crypto_vector(), indent=2))
        return 0

    def log(msg: str) -> None:
        if not args.quiet:
            print(f"[receiver] {msg}", file=sys.stderr, flush=True)

    try:
        if args.cmd == "pair":
            invite = json.loads(args.invite.read_text(encoding="utf-8"))
            client = BridgeClient(str(invite["host"]), int(invite["port"]), schema_path=args.schema,
                                  save_media_dir=args.save_media, out_path=args.out, ping_interval=args.ping_interval,
                                  log=log, name=args.name)
            opening = client.connect_pair(invite, state_path=args.state, last_ack_seq=args.last_ack_seq)
        else:
            state = json.loads(args.state.read_text(encoding="utf-8"))
            client = BridgeClient(str(state["host"]), int(state["port"]), schema_path=args.schema,
                                  save_media_dir=args.save_media, out_path=args.out, ping_interval=args.ping_interval,
                                  log=log, name=args.name)
            opening = client.connect_reconnect(state, last_ack_seq=args.last_ack_seq)
        log(f"session_open from {opening.get('server_name')} ({client.host}:{client.port})")
        deadline = time.monotonic() + args.duration if args.duration and args.duration > 0 else None
        while not client.disconnected.is_set():
            if deadline is not None and time.monotonic() >= deadline:
                break
            if deadline is not None:
                client.disconnected.wait(min(0.2, max(0.0, deadline - time.monotonic())))
            else:
                client.disconnected.wait(0.5)
        client.close(graceful=True)
        summary = client.summary()
        if args.summary:
            args.summary.parent.mkdir(parents=True, exist_ok=True)
            args.summary.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(summary, ensure_ascii=False))
        return 0
    except BridgeError as exc:
        err = {"error": exc.code, "message": exc.message}
        print(json.dumps(err, ensure_ascii=False), file=sys.stderr)
        if getattr(args, "summary", None):
            try:
                args.summary.write_text(json.dumps(err, ensure_ascii=False, indent=2), encoding="utf-8")
            except Exception:
                pass
        return 2
    except Exception as exc:
        err = {"error": type(exc).__name__, "message": str(exc)}
        print(json.dumps(err, ensure_ascii=False), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(run_cli())
