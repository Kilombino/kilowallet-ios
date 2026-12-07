#!/bin/bash
# The iOS lab client: the pinned client's commit (kw9) with only the kilobot coordinator, at its
# real onion (the iOS lab run sends that host to the lab's onion) and the lab coordinator's nostr
# key and its "regtest" book taken, so the book and notices signed by the lab are seen. Never shipped (Debug lab runs only).
set -euo pipefail
SRC=/mnt/datos2/roblosats/src/rl-kwembed
OUT=/mnt/datos3/reconstruible/kw-ios-lab/client
B=/mnt/datos3/reconstruible/kw-ios-lab/client-build
rm -rf $B; mkdir -p $B
git -C $SRC archive b8eca29f frontend LICENSE | tar -x -C $B
ln -s "$(readlink -f /mnt/datos3/reconstruible/rk2/frontend/node_modules)" $B/frontend/node_modules
python3 - <<'PY'
import json
p='/mnt/datos3/reconstruible/kw-ios-lab/client-build/frontend/static/federation.json'
d=json.load(open(p)); k=d['kilobot']; k['nostrHexPubkey']='bdcafac36f2577f4384559475608c9e8c2b21ba35b64c93fafbb43b1a494391b'
json.dump({'kilobot': k}, open(p,'w'), indent=2)
print('kilobot onion:', k['mainnet']['onion'])
PY
# the lab coordinator tags its book "regtest": take it too
python3 - <<'PY'
p='/mnt/datos3/reconstruible/kw-ios-lab/client-build/frontend/src/services/RoboPool/index.ts'
s=open(p).read(); old="if (network?.[1] === this.network) events.onevent(jsonMessage[2]);"
assert old in s; s=s.replace(old,"if (network?.[1] === this.network || network?.[1] === 'regtest') events.onevent(jsonMessage[2]);"); open(p,'w').write(s)
PY
cd $B/frontend
NODE_ENV=production nice npx webpack --config webpack.config.ts --mode production --env target=kilowallet > $OUT/webpack.log 2>&1
cd build-kilowallet/roblo && cp ../../../LICENSE . && echo "LAB build for the iOS lab run (kilobot's nostr key -> the regtest lab's); never shipped" > SOURCE
rm -f $OUT/roblo-client-lab.zip; python3 -I -c "import shutil,sys; shutil.make_archive(sys.argv[1], 'zip', '.')" $OUT/roblo-client-lab
rm -rf $B
sha256sum $OUT/roblo-client-lab.zip
