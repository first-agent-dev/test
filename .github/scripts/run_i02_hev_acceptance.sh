#!/usr/bin/env bash
# STEP-I02-2.0 runtime HEV mutations are recorded complete in ledger E194.
# Do not spend four extra connected-test sessions before the active VPN gate;
# preserve the unchanged VPN mutation sequence and strict full selector gate.
set -euo pipefail

python3 .github/scripts/run_vpn_acceptance_mutations.py
exec bash .github/scripts/run_android_acceptance.sh
