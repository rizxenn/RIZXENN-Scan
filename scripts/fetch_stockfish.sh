#!/usr/bin/env bash
# Menyiapkan Stockfish (Android arm64) sebagai app/src/main/jniLibs/arm64-v8a/libstockfish.so
set -euo pipefail
ROOT="$(pwd)"
DEST="$ROOT/app/src/main/jniLibs/arm64-v8a"
OUT="$DEST/libstockfish.so"
REPO="official-stockfish/Stockfish"
mkdir -p "$DEST"

TAG="$(gh release view --repo "$REPO" --json tagName -q .tagName)"
echo "Rilis Stockfish: $TAG"

is_arm64_elf() { file "$1" | grep -q 'ELF 64-bit.*\(ARM aarch64\|aarch64\)'; }

try_download() {
  local asset
  asset="$(gh release view "$TAG" --repo "$REPO" --json assets -q '.assets[].name' | grep -i android | grep -iE 'arm64|armv8' | head -1 || true)"
  [ -n "$asset" ] || return 1
  echo "Aset: $asset"
  rm -rf /tmp/sf && mkdir -p /tmp/sf
  gh release download "$TAG" --repo "$REPO" --pattern "$asset" --dir /tmp/sf
  (cd /tmp/sf && case "$asset" in
     *.tar|*.tar.gz|*.tgz) tar xf "$asset" ;;
     *.zip) unzip -o -q "$asset" ;;
   esac)
  local f
  while IFS= read -r f; do
    if is_arm64_elf "$f"; then cp "$f" "$OUT"; return 0; fi
  done < <(find /tmp/sf -type f -iname 'stockfish*')
  return 1
}

build_from_source() {
  echo "Membangun Stockfish dari sumber dengan NDK…"
  rm -rf /tmp/sfsrc
  git clone --depth 1 --branch "$TAG" "https://github.com/$REPO.git" /tmp/sfsrc
  local ndk="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}"
  if [ -z "$ndk" ]; then ndk="$(ls -d "${ANDROID_HOME:-/usr/local/lib/android/sdk}"/ndk/* | sort -V | tail -1)"; fi
  export PATH="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
  (cd /tmp/sfsrc/src && make -j"$(nproc)" build ARCH=armv8 COMP=ndk)
  cp /tmp/sfsrc/src/stockfish "$OUT"
}

if ! try_download; then
  echo "Aset resmi tidak ditemukan, membangun dari sumber."
  build_from_source
fi

chmod +x "$OUT"
is_arm64_elf "$OUT" || { echo "libstockfish.so bukan ELF arm64"; file "$OUT"; exit 1; }
ls -l "$OUT"
strings "$OUT" | grep -m1 -i "Stockfish" || true
echo "Stockfish terpasang dari rilis terbaru: $TAG"
