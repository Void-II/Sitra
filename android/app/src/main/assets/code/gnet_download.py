#!/usr/bin/env python3
"""G-net download pipeline (GitHub Actions side).

Downloads a URL, optionally encrypts + splits it, uploads the parts to
Google Drive (service account), and writes manifest.json describing
everything the app needs to fetch, verify, decrypt and reassemble.

Encryption format "gnet-download-v1" (mirrored in the app's
PartCrypto.kt):
  key   = PBKDF2-HMAC-SHA256(passphrase, salt[16], iterations, 32)
  part i = AES-256-GCM(key, nonce=nonce_base[8] || uint32BE(i),
                       aad=b"gnet-download-v1" || uint32BE(i),
                       plaintext=slice i)   # tag appended

Environment:
  GNET_URL, GNET_JOB_ID, GNET_SPLIT_MB, GNET_ENCRYPT (true/false),
  GNET_DRIVE_FOLDER_ID, GNET_DOWNLOAD_PASSPHRASE (secret),
  GDRIVE_SA_JSON (secret: service-account key JSON)
Output: manifest.json in the working directory.
"""

import base64
import hashlib
import json
import os
import re
import struct
import sys
import urllib.parse

import requests

FORMAT = "gnet-download-v1"
ITERATIONS = 200_000
CHUNK = 1024 * 1024


def env(name, default=""):
    return os.environ.get(name, default).strip()


def filename_from(url, headers):
    disp = headers.get("Content-Disposition", "")
    m = re.search(r"filename\*\s*=\s*UTF-8''([^;]+)", disp, re.I)
    if not m:
        m = re.search(r'filename\s*=\s*"?([^";]+)"?', disp, re.I)
    if m:
        name = urllib.parse.unquote(m.group(1).strip())
    else:
        name = urllib.parse.unquote(
            urllib.parse.urlparse(url).path.rsplit("/", 1)[-1]
        ) or "download"
    return re.sub(r'[/\\:*?"<>|]', "_", name).strip() or "download"


def download(url, dest):
    """Stream url to dest; returns (filename, size, sha256 hex)."""
    sha = hashlib.sha256()
    size = 0
    with requests.get(
        url, stream=True, timeout=(30, 300),
        headers={"User-Agent": "G-net"},
    ) as resp:
        resp.raise_for_status()
        name = filename_from(url, resp.headers)
        with open(dest, "wb") as fh:
            for block in resp.iter_content(CHUNK):
                if not block:
                    continue
                fh.write(block)
                sha.update(block)
                size += len(block)
    return name, size, sha.hexdigest()


def drive_token(sa_info):
    """OAuth2 access token for the service account (Drive scope)."""
    from google.auth.transport.requests import Request
    from google.oauth2 import service_account

    creds = service_account.Credentials.from_service_account_info(
        sa_info,
        scopes=["https://www.googleapis.com/auth/drive.file"],
    )
    creds.refresh(Request())
    return creds.token


def drive_upload(token, folder_id, path, name):
    """Resumable upload of one file; returns the Drive file id."""
    size = os.path.getsize(path)
    init = requests.post(
        "https://www.googleapis.com/upload/drive/v3/files"
        "?uploadType=resumable",
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json; charset=UTF-8",
            "X-Upload-Content-Type": "application/octet-stream",
            "X-Upload-Content-Length": str(size),
        },
        json={"name": name, "parents": [folder_id]},
        timeout=60,
    )
    init.raise_for_status()
    session_url = init.headers["Location"]
    with open(path, "rb") as fh:
        put = requests.put(
            session_url,
            data=fh,
            headers={"Content-Length": str(size)},
            timeout=(30, 1800),
        )
    put.raise_for_status()
    return put.json()["id"]


def main():
    url = env("GNET_URL")
    job_id = env("GNET_JOB_ID") or "job"
    split_mb = max(10, min(500, int(env("GNET_SPLIT_MB", "100"))))
    encrypt = env("GNET_ENCRYPT", "true").lower() == "true"
    folder_id = env("GNET_DRIVE_FOLDER_ID")
    passphrase = os.environ.get("GNET_DOWNLOAD_PASSPHRASE", "")
    sa_json = os.environ.get("GDRIVE_SA_JSON", "")
    if not url:
        sys.exit("GNET_URL is empty")
    if not folder_id or not sa_json:
        sys.exit("GNET_DRIVE_FOLDER_ID / GDRIVE_SA_JSON not configured")
    if encrypt and not passphrase:
        sys.exit("encrypt=true but GNET_DOWNLOAD_PASSPHRASE is empty")

    print(f"Downloading {url}")
    filename, size, sha256 = download(url, "payload.bin")
    print(f"{filename}: {size} bytes sha256={sha256}")

    salt = os.urandom(16)
    nonce_base = os.urandom(8)
    key = None
    if encrypt:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM

        key = hashlib.pbkdf2_hmac(
            "sha256", passphrase.encode(), salt, ITERATIONS, dklen=32
        )
        aesgcm = AESGCM(key)

    token = drive_token(json.loads(sa_json))
    split_bytes = split_mb * 1024 * 1024
    parts = []
    index = 0
    with open("payload.bin", "rb") as fh:
        while True:
            plain = fh.read(split_bytes)
            if not plain:
                break
            if encrypt:
                nonce = nonce_base + struct.pack(">I", index)
                aad = FORMAT.encode() + struct.pack(">I", index)
                blob = aesgcm.encrypt(nonce, plain, aad)
            else:
                blob = plain
            part_name = f"{filename}.part{index:03d}"
            part_path = f"part-{index}"
            with open(part_path, "wb") as out:
                out.write(blob)
            part_sha = hashlib.sha256(blob).hexdigest()
            print(f"Uploading part {index} ({len(blob)} bytes)")
            drive_id = drive_upload(token, folder_id, part_path, part_name)
            parts.append({
                "index": index,
                "name": part_name,
                "drive_id": drive_id,
                "size": len(blob),
                "sha256": part_sha,
            })
            os.remove(part_path)
            index += 1

    manifest = {
        "format": FORMAT,
        "job_id": job_id,
        "filename": filename,
        "size": size,
        "sha256": sha256,
        "parts": parts,
        "encryption": {
            "alg": "AES-256-GCM",
            "kdf": "PBKDF2-HMAC-SHA256",
            "iterations": ITERATIONS,
            "salt": base64.b64encode(salt).decode(),
            "nonce_base": base64.b64encode(nonce_base).decode(),
        } if encrypt else None,
    }
    with open("manifest.json", "w") as fh:
        json.dump(manifest, fh, indent=2)
    print(f"Done: {len(parts)} part(s), manifest.json written")


if __name__ == "__main__":
    main()
