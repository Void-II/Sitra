#!/usr/bin/env bash
# G-net download pipeline entry point (see gnet_download.py).
set -euo pipefail
cd "$(dirname "$0")/.."
pip install --quiet requests cryptography google-auth
python3 scripts/gnet_download.py
