#!/bin/sh
# The ROBLO tab's Roblosats client (roblo-client/CLIENT): checks the zip against its pinned
# SHA-256 and unpacks it into the app's resources as "roblo" (Xcode's build phase calls this with
# the destination). A zip that does not match stops the build.
set -eu
here="$(cd "$(dirname "$0")/.." && pwd)"
dest="${1:?destination folder}"
pin="$here/roblo-client/CLIENT"
file="$(sed -n 's/^file=//p' "$pin")"
want="$(sed -n 's/^sha256=//p' "$pin")"
zip="$here/roblo-client/$file"
if command -v shasum >/dev/null 2>&1; then got="$(shasum -a 256 "$zip" | cut -d' ' -f1)"; else got="$(sha256sum "$zip" | cut -d' ' -f1)"; fi
if [ "$got" != "$want" ]; then echo "error: $file is $got, roblo-client/CLIENT pins $want" >&2; exit 1; fi
rm -rf "$dest"
mkdir -p "$dest"
unzip -q "$zip" -d "$dest"
[ -f "$dest/index.html" ] || { echo "error: no index.html in $file" >&2; exit 1; }
echo "ROBLO client $file ($want) in $dest"
# Debug builds only: the regtest lab's client too, as "roblo-lab" next to it (roblo-client/lab/LAB).
if [ "${2:-}" = lab ]; then
  lpin="$here/roblo-client/lab/LAB"
  lfile="$(sed -n 's/^file=//p' "$lpin")"; lwant="$(sed -n 's/^sha256=//p' "$lpin")"; lzip="$here/roblo-client/lab/$lfile"
  if command -v shasum >/dev/null 2>&1; then lgot="$(shasum -a 256 "$lzip" | cut -d' ' -f1)"; else lgot="$(sha256sum "$lzip" | cut -d' ' -f1)"; fi
  [ "$lgot" = "$lwant" ] || { echo "error: $lfile is $lgot, roblo-client/lab/LAB pins $lwant" >&2; exit 1; }
  ldest="$(dirname "$dest")/roblo-lab"; rm -rf "$ldest"; mkdir -p "$ldest"; unzip -q "$lzip" -d "$ldest"
  echo "ROBLO lab client in $ldest (Debug only)"
fi
