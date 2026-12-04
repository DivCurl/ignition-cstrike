#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Gather a release's downloads into release/vX.Y.Z/ (gitignored): the signed modules (8.3 and 2027),
# a setup zip for gateway admins (the install guide and the game-data import scripts), a source zip
# (this repository, and Xash3D FWGS and cs16-client with their submodules at their pinned
# versions, which the GPL asks to accompany the modules), SHA256SUMS.txt and draft release notes.
# Counter-Strike's game code isn't released: each admin builds it from the source (docs/install.md).
# The source zip leaves out the game content cs16-client and ReGameDLL_CS carry, and artwork and
# prebuilt binaries in the upstream trees, which no build uses (SRC_EXCLUDE).
# With --publish, create a draft GitHub release from them, for you to review and publish on GitHub.
#
# Usage: scripts/package-release.sh [options]   (Windows: Git Bash, or scripts\package-release.ps1)
#
#   --publish          create the draft GitHub release vX.Y.Z (needs the GitHub CLI, gh, signed in,
#                      and the tag pushed)
#   --repo OWNER/NAME  the GitHub repository (default: the origin remote's)
#   --prerelease       mark the release a pre-release (default: versions below 1.0.0 are)
#
# The version is module.xml's. Before a release: bump the version, build and package every target,
# sign, run the version test, commit, and tag vX.Y.Z (docs/building.md, Releases). Without
# --publish, what would stop a release (uncommitted changes, no vX.Y.Z tag at HEAD, unsigned
# modules) is only a warning, and unsigned modules stand in, so the files can be tried; --publish
# refuses them. Needs git, tar, and zip (or bsdtar, or Python) for the zips; openssl for a signed
# module's certificate.
set -euo pipefail

# --- This module's settings ---
PRODUCT=ignition-cstrike
TITLE="Ignition Counter-Strike"
MODULE_PREFIX=cstrike-perspective
TARGET_SUFFIXES=("" "-ign2027")
TARGET_NAMES=("Ignition 8.3.0 or later" "Ignition 2027.x")
SETUP_FILES=(LICENSE LICENSE-EXCEPTION CREDITS.md scripts/import-game-data.ps1 scripts/import-game-data.sh)
INSTALL_GUIDE=docs/install.md
# Left out of the source zip: game content in the upstream trees, not source, and not used by the
# build (sounds, maps, graphics and Turtle Rock's bot files; ReGameDLL_CS's test maps and tools)
SRC_EXCLUDE=(upstream/cs16-client-src/3rdparty/cs16client-extras upstream/cs16-client-src/3rdparty/ReGameDLL_CS/regamedll/extra
    upstream/cs16-client-src/android upstream/cs16-client-src/3rdparty/ReGameDLL_CS/regamedll/lib
    upstream/cs16-client-src/3rdparty/ReGameDLL_CS/.github/media upstream/cs16-client-src/3rdparty/ReGameDLL_CS/regamedll/msvc/icon.ico
    upstream/xash3d-fwgs-src/android/app/src/asan upstream/xash3d-fwgs-src/engine/platform/psvita/sce_sys/livearea/contents/bg.png
    upstream/xash3d-fwgs-src/Documentation/images)
SUMMARY="Counter-Strike in Ignition: the game runs in each player's browser (Xash3D FWGS and Counter-Strike's game code as WebAssembly, drawing with WebGL), the gateway serves it and runs the matches' servers, with bots. Bring your own Counter-Strike game data."

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PUBLISH=false
REPO=""
PRE=false
while [ $# -gt 0 ]; do
    case "$1" in
        --publish)    PUBLISH=true ;;
        --repo)       [ $# -ge 2 ] || { sed -n '5,26p' "$0"; exit 1; }; REPO="$2"; shift ;;
        --prerelease) PRE=true ;;
        *) sed -n '5,26p' "$0"; exit 1 ;;
    esac
    shift
done

die() { echo "ERROR: $*" >&2; exit 1; }
command -v git >/dev/null || die "git not found"

# A Python that runs (Windows' python3 may be a store stub), or nothing
PYTHON=""
for p in python3 python; do
    if command -v "$p" >/dev/null && "$p" -c 'import zipfile' >/dev/null 2>&1; then PYTHON="$p"; break; fi
done

# make_zip ZIP PARENT NAME: a zip of folder PARENT/NAME, NAME its top folder
make_zip() {
    local zip="$1" parent="$2" name="$3" wintar=/c/Windows/System32/tar.exe
    rm -f "$zip"
    if command -v zip >/dev/null; then
        (cd "$parent" && zip -qr "$zip" "$name")
    elif tar --version 2>/dev/null | grep -q bsdtar; then
        tar -a -c -f "$zip" -C "$parent" "$name"
    elif [ -x "$wintar" ] && command -v cygpath >/dev/null; then
        "$wintar" -a -c -f "$(cygpath -w "$zip")" -C "$(cygpath -w "$parent")" "$name"
    elif [ -n "$PYTHON" ]; then
        (cd "$parent" && "$PYTHON" -m zipfile -c "$zip" "$name")
    else
        die "no zip, bsdtar or Python to make $zip"
    fi
}

# One file from a zip, to stdout
unzip_file() {
    if command -v unzip >/dev/null; then unzip -p "$1" "$2"
    elif [ -n "$PYTHON" ]; then "$PYTHON" -c 'import sys, zipfile; sys.stdout.buffer.write(zipfile.ZipFile(sys.argv[1]).read(sys.argv[2]))' "$1" "$2"
    else die "no unzip or Python to read $1"; fi
}

sha256() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

FULL=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$ROOT/ignition-module/module.xml" | head -1)
VER=$(echo "$FULL" | cut -d. -f1-3)
TAG="v$VER"
case "$VER" in 0.*) PRE=true ;; esac
OUT="$ROOT/release/$TAG"

echo
echo "=== $TITLE $VER ($TAG, module $FULL)$([ "$PRE" = true ] && echo ', pre-release') ==="

# --- What would stop a release ---
problems=()
[ -z "$(git -C "$ROOT" status --porcelain)" ] || problems+=("uncommitted changes (git status)")
HEAD=$(git -C "$ROOT" rev-parse HEAD)
tag_commit=$(git -C "$ROOT" rev-parse -q --verify "refs/tags/$TAG^{commit}" || true)
if [ -z "$tag_commit" ]; then problems+=("no tag $TAG (git tag $TAG)")
elif [ "$tag_commit" != "$HEAD" ]; then problems+=("tag $TAG is not at HEAD"); fi

BUILD="$ROOT/ignition-module/build"
MOD_FILES=(); MOD_FOR=(); MOD_SIGNED=()
for i in "${!TARGET_SUFFIXES[@]}"; do
    s="${TARGET_SUFFIXES[$i]}"
    signed="$BUILD/$MODULE_PREFIX-v$FULL$s-signed.modl"
    plain="$BUILD/$MODULE_PREFIX-v$FULL$s.modl"
    if [ -f "$signed" ]; then
        MOD_FILES+=("$signed"); MOD_SIGNED+=(true)
    elif [ -f "$plain" ]; then
        problems+=("$(basename "$plain") is not signed")
        MOD_FILES+=("$plain"); MOD_SIGNED+=(false)
    else
        die "no module for ${TARGET_NAMES[$i]}: $(basename "$signed") (ignition-module/package-cstrike-modl.sh)"
    fi
    MOD_FOR+=("${TARGET_NAMES[$i]}")
done

if [ -z "$REPO" ]; then
    url=$(git -C "$ROOT" remote get-url origin 2>/dev/null || true)
    REPO=$(echo "$url" | sed -n 's#.*github\.com[:/]\([^/]*/[^/]*\)$#\1#p' | sed 's#\.git$##')
fi
if [ "$PUBLISH" = true ]; then
    [ -n "$REPO" ] || problems+=("no GitHub repository (an origin remote, or --repo OWNER/NAME)")
    command -v gh >/dev/null || problems+=("the GitHub CLI (gh) is not installed (https://cli.github.com, then gh auth login)")
fi
if [ ${#problems[@]} -gt 0 ]; then
    for p in "${problems[@]}"; do echo "  ! $p"; done
    [ "$PUBLISH" = true ] && die "not publishing; fix the above first"
    echo "  (warnings only without --publish)"
fi

# --- The upstream source trees and toolchain versions, as scripts/get-toolchain.sh pins them ---
TOOLCHAIN="$ROOT/scripts/get-toolchain.sh"
UP_DIRS=(xash3d-fwgs-src cs16-client-src)
UP_REPOS=("$(sed -n 's/^FWGS_REPO=//p' "$TOOLCHAIN")" "$(sed -n 's/^CS16_REPO=//p' "$TOOLCHAIN")")
UP_COMMITS=("$(sed -n 's/^FWGS_COMMIT=\([0-9a-f]*\).*/\1/p' "$TOOLCHAIN")" "$(sed -n 's/^CS16_COMMIT=\([0-9a-f]*\).*/\1/p' "$TOOLCHAIN")")
UP_LICENSES=("GPL v3 or later" "GPL v2 or later with an exception, parts Valve's Half Life 1 SDK License; its submodules their own (ReGameDLL_CS MIT, mainui_cpp GPL v3 or later with parts v2 or later, MiniUTL BSD, YaPB the Unlicense)")
for c in "${UP_COMMITS[@]}"; do [ ${#c} -eq 40 ] || die "no pinned commit found in scripts/get-toolchain.sh"; done
TOOLS=()
v=$(sed -n 's/^WASI_SDK_VERSION=//p' "$TOOLCHAIN"); [ -z "$v" ] || TOOLS+=("wasi-sdk $v (the multiplayer server's compiler, wasi-libc and libc++)")
v=$(sed -n 's/^EMSCRIPTEN_VERSION=//p' "$TOOLCHAIN"); [ -z "$v" ] || TOOLS+=("Emscripten $v (the browser client's compiler, its C library and SDL)")

STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT
rm -rf "$OUT"
mkdir -p "$OUT"

# --- The modules ---
for f in "${MOD_FILES[@]}"; do cp "$f" "$OUT/"; done

# --- The setup zip: the install guide (its links to the docs made absolute, at this tag) and the scripts ---
SETUP_NAME="$PRODUCT-$VER-setup"
SETUP="$STAGE/$SETUP_NAME"
mkdir -p "$SETUP/scripts"
for f in "${SETUP_FILES[@]}"; do cp "$ROOT/$f" "$SETUP/$f"; done
if [ -n "$REPO" ]; then
    base="https://github.com/$REPO/blob/$TAG"
    docs_dir=$(dirname "$INSTALL_GUIDE")
    sed -e "s#](\.\./\([^)]*\))#]($base/\1)#g" \
        -e "s#](\([A-Za-z0-9_-]*\.md\(\#[^)]*\)\{0,1\}\))#]($base/$docs_dir/\1)#g" \
        "$ROOT/$INSTALL_GUIDE" > "$SETUP/INSTALL.md"
else
    cp "$ROOT/$INSTALL_GUIDE" "$SETUP/INSTALL.md"
fi
make_zip "$OUT/$SETUP_NAME.zip" "$STAGE" "$SETUP_NAME"

# --- The source zip: this repository at HEAD, and the upstream trees at their pins under upstream/,
# each with the submodules it builds with (git archive leaves submodules out: each its own) ---
SRC_NAME="$PRODUCT-$VER-source"
SRC="$STAGE/$SRC_NAME"
mkdir -p "$SRC"
LINKS="$SRC/SYMLINKS.txt"
# unpack DIR REV [PREFIX]: DIR's tree at REV into the source folder (core.autocrlf off: the files as
# committed, LF, whichever machine makes the release). Symbolic links are left out, as tar on
# Windows can't make them and a zip made there can't hold them; SYMLINKS.txt lists each one with
# its target (mbedtls has some, in example folders the build doesn't use)
unpack() {
    local dir="$1" rev="$2" prefix="${3:-}" entry meta path mode type obj ex=()
    local x
    for x in ${SRC_EXCLUDE[@]+"${SRC_EXCLUDE[@]}"}; do
        case "$prefix" in "$x"/*|"$x/") return 0 ;; esac   # a submodule inside a folder left out
        ex+=("--exclude=$x")
    done
    while IFS= read -r -d '' entry; do
        meta="${entry%%$'\t'*}"; path="${entry#*$'\t'}"
        read -r mode type obj <<< "$meta"
        [ "$mode" = 120000 ] || continue
        ex+=("--exclude=$prefix$path")
        printf '%s -> %s\n' "$prefix$path" "$(git -C "$dir" cat-file -p "$obj")" >> "$LINKS"
    done < <(git -C "$dir" ls-tree -r -z --full-tree "$rev")
    git -C "$dir" -c core.autocrlf=false archive --format=tar ${prefix:+--prefix="$prefix"} "$rev" \
        | tar -x ${ex[@]+"${ex[@]}"} -C "$SRC"
}
unpack "$ROOT" HEAD
rows=""
for i in "${!UP_DIRS[@]}"; do
    d="$ROOT/vendor/${UP_DIRS[$i]}"
    [ -d "$d/.git" ] || die "vendor/${UP_DIRS[$i]} is missing (scripts/get-toolchain.sh)"
    git -C "$d" cat-file -e "${UP_COMMITS[$i]}^{commit}" 2>/dev/null \
        || die "vendor/${UP_DIRS[$i]} lacks the pinned commit ${UP_COMMITS[$i]} (scripts/get-toolchain.sh)"
    unpack "$d" "${UP_COMMITS[$i]}" "upstream/${UP_DIRS[$i]}/"
    subs=0
    while read -r path sha; do
        [ -n "$path" ] || continue
        unpack "$d/$path" "$sha" "upstream/${UP_DIRS[$i]}/$path/"
        subs=$((subs + 1))
    done < <(git -C "$d" submodule foreach --quiet --recursive 'echo "$displaypath $sha1"')
    [ "$subs" -eq 1 ] && subw="1 submodule" || subw="$subs submodules"
    rows+="| \`upstream/${UP_DIRS[$i]}/\` | ${UP_REPOS[$i]} | \`${UP_COMMITS[$i]}\`, with $subw at the commits it records | ${UP_LICENSES[$i]} |"$'\n'
done
links=""
if [ -s "$LINKS" ]; then
    links=$'\n'"$(wc -l < "$LINKS" | tr -d ' ') symbolic links are left out (a zip made on Windows can't hold them):
\`SYMLINKS.txt\` lists each with its target, and \`ln -s TARGET LINK\` makes it again. None is
needed to build the modules."$'\n'
fi
tools=""
for t in ${TOOLS[@]+"${TOOLS[@]}"}; do tools+="- $t"$'\n'; done
cat > "$SRC/SOURCES.md" <<EOF
# Sources of $TITLE $VER

This folder is the complete source of the release's modules: this repository at \`$TAG\`
(commit \`$HEAD\`), and, under \`upstream/\`, the source trees it builds with, at the versions
\`scripts/get-toolchain.sh\` pins (this repository's \`engine/patches/\` are applied to them):

| Folder | Repository | Commit | License |
|---|---|---|---|
${rows%$'\n'}
$links
To build, follow \`docs/building.md\`. \`scripts/get-toolchain.sh\` fetches its own copies of these
trees into \`vendor/\`, with the compilers, which are not included here:

${tools%$'\n'}

The game code (cs16-client's client and menu and ReGameDLL_CS's server, built from
\`upstream/cs16-client-src/\`) isn't in the modules and isn't released: \`docs/install.md\` says how
to build it, and \`gamecode/licenses/\` holds its licenses. Left out of \`upstream/cs16-client-src/\`:
the game content it carries, which no build uses (\`3rdparty/cs16client-extras/\`: sounds, maps,
graphics and bot files; \`3rdparty/ReGameDLL_CS/regamedll/extra/\`: test maps, tools and bot files),
and artwork, screenshots and prebuilt binaries no build uses: cs16-client's \`android/\` (its
launcher icons are Valve's artwork); ReGameDLL_CS's \`regamedll/lib/\` (prebuilt Linux libraries),
\`.github/media/\` (gameplay captures) and \`regamedll/msvc/icon.ico\`; and from
\`upstream/xash3d-fwgs-src/\` the prebuilt sanitizer libraries in \`android/app/src/asan/\`, the
documentation's screenshots (\`Documentation/images/\`) and the PS Vita start screen
(\`engine/platform/psvita/sce_sys/livearea/contents/bg.png\`).
The other components the modules include (Chicory, ASM, and the compilers' libraries) are under
permissive licenses; \`CREDITS.md\` lists them with their versions, and the module serves their
license texts at \`/system/cstrike/licenses\`.
EOF
make_zip "$OUT/$SRC_NAME.zip" "$STAGE" "$SRC_NAME"

# --- Checksums ---
: > "$STAGE/sums"
for f in $(cd "$OUT" && ls | LC_ALL=C sort -f); do
    echo "$(sha256 "$OUT/$f")  $f" >> "$STAGE/sums"
done
mv "$STAGE/sums" "$OUT/SHA256SUMS.txt"

# --- The modules' certificate, from the first signed module ---
cert_line=""
for i in "${!MOD_FILES[@]}"; do
    [ "${MOD_SIGNED[$i]}" = true ] || continue
    command -v openssl >/dev/null || die "openssl not found (it reads the signed module's certificate)"
    unzip_file "${MOD_FILES[$i]}" certificates.p7b > "$STAGE/cert.p7b"
    openssl pkcs7 -inform DER -in "$STAGE/cert.p7b" -print_certs 2>/dev/null > "$STAGE/cert.pem" \
        || openssl pkcs7 -in "$STAGE/cert.p7b" -print_certs > "$STAGE/cert.pem"
    subject=$(openssl x509 -in "$STAGE/cert.pem" -noout -subject -nameopt RFC2253 | sed -e 's/^subject=//' -e 's/\([^\]\),/\1, /g')
    fp=$(openssl x509 -in "$STAGE/cert.pem" -noout -fingerprint -sha256 | sed 's/^.*=//')
    cert_line="**Module certificate** (self-signed; the gateway asks you to accept it): \`$subject\`, SHA-256 fingerprint \`$fp\`."
    break
done

# --- Draft release notes (edited on the draft before publishing) ---
rows=""
for i in "${!MOD_FILES[@]}"; do
    note=""; [ "${MOD_SIGNED[$i]}" = true ] || note=" (UNSIGNED)"
    rows+="| \`$(basename "${MOD_FILES[$i]}")\` | The module, for ${MOD_FOR[$i]}$note |"$'\n'
done
install_link=""; [ -z "$REPO" ] || install_link=" ([on GitHub](https://github.com/$REPO/blob/$TAG/$INSTALL_GUIDE))"
NOTES="$OUT/release-notes.md"
{
    echo "$SUMMARY"
    echo
    echo "## What's new"
    echo
    echo "- (write this before publishing)"
    echo
    echo "## Downloads"
    echo
    echo "| File | What it is |"
    echo "|---|---|"
    printf '%s' "$rows"
    echo "| \`$SETUP_NAME.zip\` | \`INSTALL.md\` and the scripts that copy your Counter-Strike game data to the gateway |"
    echo "| \`$SRC_NAME.zip\` | The complete source: this repository at \`$TAG\`, and Xash3D FWGS and cs16-client at their pinned versions |"
    echo "| \`SHA256SUMS.txt\` | Checksums of the files above |"
    echo
    echo "To install, see \`INSTALL.md\` in the setup zip$install_link."
    [ -z "$cert_line" ] || { echo; echo "$cert_line"; }
} > "$NOTES"

echo
echo "Release files in $OUT"
(cd "$OUT" && for f in $(ls | LC_ALL=C sort -f); do
    printf '  %-62s %9s\n' "$f" "$(awk -v b="$(wc -c < "$f")" 'BEGIN { if (b >= 1048576) printf "%.1f MB", b / 1048576; else printf "%.1f KB", b / 1024 }')"
done)
echo "  (release-notes.md is the draft text; it is not attached)"

# --- The draft GitHub release ---
if [ "$PUBLISH" = true ]; then
    if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
        die "release $TAG already exists on $REPO (delete the draft on GitHub to make it again)"
    fi
    assets=()
    for f in $(cd "$OUT" && ls | LC_ALL=C sort -f); do [ "$f" = release-notes.md ] || assets+=("$OUT/$f"); done
    pre=(); [ "$PRE" = true ] && pre=(--prerelease)
    gh release create "$TAG" --repo "$REPO" --draft --verify-tag --title "$TITLE $VER" \
        --notes-file "$NOTES" ${pre[@]+"${pre[@]}"} "${assets[@]}" \
        || die "gh release create failed (is the tag pushed? git push origin $TAG)"
    echo
    echo "Draft release $TAG created on $REPO. Review it on GitHub (Releases), edit What's new, then Publish."
else
    echo
    echo "Not published. With --publish, these become a draft release $TAG on ${REPO:-GitHub (no origin remote yet)}."
fi
