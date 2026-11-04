#!/usr/bin/env python3
"""Diagnóstico de RealtimeKit (crea reuniones de prueba vacías; no empieza ninguna grabación).

Envía a la API de Cloudflare variantes del cuerpo que usa el backend para ver cuál da HTTP 400 y qué mensaje devuelve.
- El token de la API se pide por teclado (no se muestra ni se guarda).
- La cuenta, la app, el bucket y el preset (no secretos) se leen de la base de producción por SSH.
- Las credenciales de la bandeja NO se usan: el cuerpo lleva valores falsos.
Uso: python3 scripts/diagnostico-realtimekit.py
"""
import getpass
import json
import subprocess
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone

SQL = ("SELECT key||'='||value_plain FROM platform_setting WHERE key IN "
       "('meetings.realtimekit.account_id','meetings.realtimekit.app_id','meetings.realtimekit.inbox_bucket',"
       "'meetings.realtimekit.preset_host')")


def settings():
    out = subprocess.run(
        ["ssh", "-o", "BatchMode=yes", "root@94.130.223.29",
         "pct exec 103 -- docker exec -i infra-postgres-1 psql -U aulas -d aulas -At -f -"],
        input=SQL, capture_output=True, text=True, check=True).stdout
    return dict(line.split("=", 1) for line in out.splitlines() if "=" in line)


def call(base, token, method, path, body=None):
    req = urllib.request.Request(base + path, method=method, headers={
        "Authorization": "Bearer " + token, "Accept": "application/json", "Content-Type": "application/json"},
        data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        raw = e.read().decode(errors="replace")
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {"raw": raw[:500]}


def full(account, bucket, path="tenant/evento", with_bucket_cfg=True, with_codecs=True, with_storage=True, storage_type="cloudflare"):
    rec = {"file_name_prefix": "diag_", "max_seconds": 3600}
    if with_codecs:
        rec["video_config"] = {"codec": "H264"}
        rec["audio_config"] = {"codec": "AAC", "channel": "stereo"}
    if with_storage:
        rec["storage_config"] = {"type": storage_type, "access_key": "falsa", "secret": "falsa", "bucket": bucket,
                                 "path": path, "account_id": account}
    if with_bucket_cfg:
        rec["realtimekit_bucket_config"] = {"enabled": True}
    return {"title": "diagnostico", "record_on_start": True, "persist_chat": False, "recording_config": rec}


def main():
    s = settings()
    account, app = s["meetings.realtimekit.account_id"], s["meetings.realtimekit.app_id"]
    bucket, preset = s["meetings.realtimekit.inbox_bucket"], s.get("meetings.realtimekit.preset_host", "group_call_host")
    token = getpass.getpass("Token de la API de Cloudflare (no se muestra): ").strip()
    base = f"https://api.cloudflare.com/client/v4/accounts/{account}/realtime/kit/{app}"
    print(f"\ncuenta {account[:4]}…  app {app[:8]}…  bucket {bucket}\n")

    st, d = call(base, token, "GET", "/presets")
    names = [p.get("name") for p in d.get("data", [])] if isinstance(d.get("data"), list) else d
    print(f"[sonda] GET /presets -> {st}\n        presets: {names}\n")

    variants = [
        ("mínimo (solo título)", {"title": "diagnostico"}),
        ("cuerpo completo del backend", full(account, bucket)),
        ("sin realtimekit_bucket_config", full(account, bucket, with_bucket_cfg=False)),
        ("sin video_config/audio_config", full(account, bucket, with_codecs=False)),
        ("sin storage_config", full(account, bucket, with_storage=False)),
        ("path «/»", full(account, bucket, path="/")),
        ("tipo aws (alternativa)", full(account, bucket, storage_type="aws")),
    ]
    first_ok = None
    for label, body in variants:
        st, d = call(base, token, "POST", "/meetings", body)
        mid = d.get("data", {}).get("id") if isinstance(d.get("data"), dict) else None
        print(f"[{label}] -> {st}")
        if st >= 400:
            print("        ", json.dumps(d, ensure_ascii=False)[:600])
        elif mid and not first_ok:
            first_ok = mid
    print()
    if first_ok:
        exp = (datetime.now(timezone.utc) + timedelta(hours=1)).replace(microsecond=0).isoformat().replace("+00:00", "Z")
        body = {"custom_participant_id": str(uuid.uuid4()), "preset_name": preset, "name": "Diagnostico",
                "token": {"expires_on": exp}}
        st, d = call(base, token, "POST", f"/meetings/{first_ok}/participants", body)
        print(f"[alta de participante] -> {st}")
        if st >= 400:
            print("        ", json.dumps(d, ensure_ascii=False)[:600])
        else:
            print("         ok (campo token presente:", bool(d.get("data", {}).get("token")), ")")
    else:
        print("[alta de participante] no se probó: ninguna variante creó la reunión")


if __name__ == "__main__":
    main()
