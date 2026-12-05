#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
VPS=ec2-user@169.58.157.64
KEY=~/.ssh/nilalakshan.pem
ZIP=~/storage/downloads/OpenSight-ai-clean.zip
OUT=~/storage/downloads/OpenSight_keystore_backup.tgz
[ -f "$ZIP" ] || { echo "Missing $ZIP"; exit 1; }
L=$(sha256sum "$ZIP" | cut -d' ' -f1)
scp -i $KEY "$ZIP" $VPS:/tmp/opensight_src.zip && rm "$ZIP"
ssh -t -i $KEY $VPS "set -e; R=\$(sha256sum /tmp/opensight_src.zip | cut -d' ' -f1); [ \"\$R\" = \"$L\" ] || { echo sha256 mismatch; exit 1; }; rm -rf /tmp/opensight_src; mkdir /tmp/opensight_src; unzip -q /tmp/opensight_src.zip -d /tmp/opensight_src; rm /tmp/opensight_src.zip; sudo bash /tmp/opensight_src/ops/setup_vps.sh"
scp -i $KEY $VPS:/home/ec2-user/opensight_keystore_backup.tgz "$OUT"
echo "Keystore backup saved to $OUT"
