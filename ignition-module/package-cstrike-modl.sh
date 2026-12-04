#!/bin/bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# package-cstrike-modl.sh
# Packages the Counter-Strike Perspective Ignition module into deployable .modl files.
#
# Run from the repo root or the ignition-module directory:
#   bash ignition-module/package-cstrike-modl.sh [options]
#
# What it builds (each from the jar Maven made, as it is):
#   (no option)        the 8.3 release:   cstrike-perspective-vX.Y.Z.modl
#   --target 2027      the 2027 release:  cstrike-perspective-vX.Y.Z-ign2027.modl
#   --target all       the 8.3 and 2027 releases
#   --all              everything: the 8.3 and 2027 releases
#   --no-sign          no signing
#
# Modules come from gateway/target/gateway.jar (mvn clean package). The jar is checked first: its
# browser client and match server must be exactly the client and server builds.
#
# Target lines: 8.3 requires Ignition 8.3.0+ (module.xml); 2027 declares Ignition 2027.2.0+ (2027.x
# gateways refuse 8.3-declared modules), the same compiled code (8.3 SDK), smoke-tested on
# 2027.2.0-beta2 (scripts/test-ignition-versions), not compiled against the 2027 SDK.
#
# Signing: if signing/cstrike-signing.p12 (or $CSTRIKE_SIGNING_KEYSTORE) exists, each module is also
# signed (signing/sign-modl.sh), as ...-signed.modl. The keystore password is asked once for the whole
# run, unless $CSTRIKE_SIGNING_PASSWORD is set. Create a keystore once with signing/new-signing-cert.sh.
#
# Staging is done in a temporary folder to avoid file-lock conflicts with open editors. Without zip
# (Git Bash has none), Python's zipfile packs the module.

set -e

# Declared minimum Ignition version for the 2027.x build.
IGN2027_MIN_VERSION="2027.2.0"

NO_SIGN=0
TARGET="8.3"
ALL=0
while [ $# -gt 0 ]; do
    case "$1" in
        --no-sign) NO_SIGN=1 ;;
        --target)  TARGET="${2:-}"; shift ;;
        --all)     ALL=1 ;;
        *) echo "ERROR: unknown option $1 (use --no-sign, --target 8.3|2027|all, --all)" >&2; exit 1 ;;
    esac
    shift
done
case "$TARGET" in 8.3|2027|all) ;; *) echo "ERROR: --target must be 8.3, 2027 or all" >&2; exit 1 ;; esac

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"   # <repo>/ignition-module/
SRC="$(dirname "$SCRIPT_DIR")"                                # <repo>/
OUT="$SCRIPT_DIR/build"                                       # <repo>/ignition-module/build/
TMP="${TMPDIR:-${TEMP:-/tmp}}"

# The modules to build: target and kind (release)
TARGETS=("$TARGET"); [ "$TARGET" = "all" ] && TARGETS=(8.3 2027)
KINDS=(release)
if [ $ALL -eq 1 ]; then TARGETS=(8.3 2027); fi

# Read version from module.xml
if command -v xmllint &>/dev/null; then
    VER=$(xmllint --xpath 'string(/modules/module/version)' "$SCRIPT_DIR/module.xml")
else
    VER=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
fi

echo ""
echo "============================================================"
echo "  Counter-Strike Perspective Module Packager  v$VER"
echo "============================================================"
echo "  Targets: ${TARGETS[*]}   Kinds: ${KINDS[*]}"
echo "  Source:  $SRC"
echo "  Output:  $OUT"
echo "============================================================"
echo ""
mkdir -p "$OUT"

# Every jar checked before anything is packaged: a bad jar must not leave half the set built
for KIND in "${KINDS[@]}"; do
    JAR="$SCRIPT_DIR/gateway/target/gateway.jar"; BUILD_CMD="mvn clean package"
    [ -f "$JAR" ] || { echo "ERROR: missing $JAR - build it first (scripts/build-client.sh, scripts/build-server.sh, then $BUILD_CMD in ignition-module/)" >&2; exit 1; }
    python -I "$SCRIPT_DIR/../scripts/lib/check-jar-client.py" "$JAR" "$SCRIPT_DIR/../client/build/web" "$SCRIPT_DIR/../server/build" "$SCRIPT_DIR/../build/gamecode" || exit 1
done

# Signing: one keystore password for the whole run
KEYSTORE="${CSTRIKE_SIGNING_KEYSTORE:-$SCRIPT_DIR/signing/cstrike-signing.p12}"
SIGN=0
if [ $NO_SIGN -eq 0 ] && [ -f "$KEYSTORE" ]; then
    SIGN=1
    PWFILE="${KEYSTORE%.*}.password"
    if [ -z "${CSTRIKE_SIGNING_PASSWORD:-}" ] && [ ! -f "$PWFILE" ]; then
        read -rsp "Password for $(basename "$KEYSTORE"): " CSTRIKE_SIGNING_PASSWORD; echo
    fi
    export CSTRIKE_SIGNING_PASSWORD
fi

# zip, or Python's zipfile where there is none (Git Bash)
pack() {   # pack ZIP DIR
    if command -v zip >/dev/null; then
        (cd "$2" && zip -q "$1" *)
    else
        python -I -c "import os, sys, zipfile
z = zipfile.ZipFile(sys.argv[1], 'w', zipfile.ZIP_DEFLATED)
for n in sorted(os.listdir(sys.argv[2])):
    z.write(os.path.join(sys.argv[2], n), n)
z.close()" "$1" "$2"
    fi
}

BUILT=()
for T in "${TARGETS[@]}"; do
    for KIND in "${KINDS[@]}"; do
        if [ "$T" = "2027" ]; then
            MIN_IGN="$IGN2027_MIN_VERSION"; SUFFIX="-ign2027"
        else
            MIN_IGN=$(sed -n 's:.*<requiredIgnitionVersion>\(.*\)</requiredIgnitionVersion>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
            SUFFIX=""
        fi
        JARDIR="$SCRIPT_DIR/gateway/target"
        STAGE="$TMP/cstrike-modl-stage$SUFFIX"
        echo "--- Ignition $T, $KIND (requires $MIN_IGN+)"
        rm -rf "$STAGE"
        mkdir -p "$STAGE"
        # gateway.jar (with the browser client inside); any further jars module.xml lists, which the gateway build
        # copies to gateway/target/lib/ as <groupId>.<artifactId>.jar. Every jar module.xml lists must exist.
        cp "$SCRIPT_DIR/module.xml" "$STAGE/module.xml"
        for JAR in $(sed -n 's:.*<jar scope="[A-Z]*">\(.*\)</jar>.*:\1:p' "$SCRIPT_DIR/module.xml"); do
            if [ "$JAR" = "gateway.jar" ]; then FROM="$JARDIR/gateway.jar"; else FROM="$JARDIR/lib/$JAR"; fi
            [ -f "$FROM" ] || { echo "ERROR: missing $FROM - build the module first" >&2; exit 1; }
            cp "$FROM" "$STAGE/$JAR"
        done
        # Target line, in the STAGED module.xml only
        sed -i.bak "s:<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>:<requiredIgnitionVersion>$MIN_IGN</requiredIgnitionVersion>:" "$STAGE/module.xml"
        rm -f "$STAGE/module.xml.bak"
        ZIP="$TMP/cstrike-perspective-v$VER$SUFFIX.zip"
        MODL="$OUT/cstrike-perspective-v$VER$SUFFIX.modl"
        rm -f "$ZIP" "$MODL" "${MODL%.modl}-signed.modl"   # never leave a stale signed build behind
        pack "$ZIP" "$STAGE"
        cp "$ZIP" "$MODL"
        rm -f "$ZIP"
        BUILT+=("$MODL")
        if [ $SIGN -eq 1 ]; then
            bash "$SCRIPT_DIR/signing/sign-modl.sh" "$MODL" \
                || { echo "Signing failed; the unsigned module is still available: $MODL" >&2; exit 1; }
            BUILT+=("${MODL%.modl}-signed.modl")
        fi
    done
done

echo ""
echo "Built:"
for f in "${BUILT[@]}"; do
    printf "  %-60s %s\n" "$(basename "$f")" "$(du -h "$f" | cut -f1)"
done
if [ $NO_SIGN -eq 1 ]; then
    echo "Not signed (--no-sign)."
elif [ $SIGN -eq 0 ]; then
    echo "Not signed: no keystore at $KEYSTORE (create one with: bash ignition-module/signing/new-signing-cert.sh)"
fi
