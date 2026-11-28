#!/usr/bin/env bash
# Keep the Android acceptance selector set unchanged; run HEV sensitivity checks first.
set -euo pipefail

python3 .github/scripts/run_hev_smoke_mutations.py
python3 .github/scripts/run_vpn_acceptance_mutations.py
exec bash .github/scripts/run_android_acceptance.sh
