#!/usr/bin/env bash
# Fetches the exact third-party sources the AirPlay module is built from (pinned commits) and applies the
# upstream android-airplay-server patches to UxPlay. Run once before building the "airplay" receiver flavour.
#
#   ./airplay/fetch-third-party.sh        (from the android/ folder)
#
# Every component keeps its own LICENSE/COPYING files. See airplay/THIRD_PARTY.md.
set -euo pipefail
cd "$(dirname "$0")/src/main/cpp"
mkdir -p third_party
cd third_party

fetch() { # name url commit
  local name=$1 url=$2 commit=$3
  if [ -d "$name/.git" ] && [ "$(git -C "$name" rev-parse HEAD)" = "$commit" ]; then
    echo "✓ $name already at $commit"; return
  fi
  rm -rf "$name"
  git init -q "$name"
  git -C "$name" remote add origin "$url"
  git -C "$name" fetch -q --depth 1 origin "$commit"
  git -C "$name" checkout -q FETCH_HEAD
  echo "✓ $name @ $commit"
}

# Pinned to the submodule commits of jqssun/android-airplay-server @ a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea
fetch UxPlay        https://github.com/FDH2/UxPlay.git                 df67c212a433cf6dda3676dd40c097900d24e645
fetch libplist      https://github.com/libimobiledevice/libplist.git   f41b1ea67045e0c09339974d83e389972d84f166
fetch openssl-cmake https://github.com/viaduck/openssl-cmake.git       4edd36a8dab5f85a8f92650b5bdf6e0cab13aab8
fetch ffmpeg        https://github.com/FFmpeg/FFmpeg.git               38b88335f99e76ed89ff3c93f877fdefce736c13

# Apply android-airplay-server's UxPlay patches (same as its applyUxplayPatches Gradle task).
git -C UxPlay checkout -q -- .
for p in ../patches/UxPlay/*.patch; do
  git -C UxPlay apply --unidiff-zero "$(cd "$(dirname "$p")" && pwd)/$(basename "$p")"
  echo "  patched: $(basename "$p")"
done
echo "Third-party sources ready."
