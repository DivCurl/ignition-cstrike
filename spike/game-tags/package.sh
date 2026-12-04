#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Builds the tag check helper (a test-only module that reads [GameCStrike] through the gateway's
# tag manager, applies a tag JSON and lists alarms) as build/cstrike-tagcheck.modl, unsigned.
# Install it beside the module on a test gateway made with --modl and allowunsignedmodules (the
# setup script's default): copy it to user-lib/modules/ and add an entry for "tagcheck.cstrike" to
# data/modules.json (as the module's own entry, certFingerprint ""), then restart the gateway.
# Usage: spike/game-tags/package.sh
set -euo pipefail
cd "$(dirname "$0")"
mvn -o -q clean package
mkdir -p build
python -I -c "
import zipfile
z = zipfile.ZipFile('build/cstrike-tagcheck.modl', 'w', zipfile.ZIP_DEFLATED)
z.write('target/gateway.jar', 'gateway.jar'); z.write('module.xml', 'module.xml'); z.close()"
echo "Built spike/game-tags/build/cstrike-tagcheck.modl"
