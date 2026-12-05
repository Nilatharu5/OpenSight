#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
VPS=ec2-user@169.58.157.64
KEY=~/.ssh/nilalakshan.pem
KIND=${1:-debug}
case $KIND in
  debug) T=assembleDebug; F=app/build/outputs/apk/debug/app-debug.apk; E=apk ;;
  release) T=assembleRelease; F=app/build/outputs/apk/release/app-release.apk; E=apk ;;
  aab) T=bundleRelease; F=app/build/outputs/bundle/release/app-release.aab; E=aab ;;
  *) echo "use: debug, release or aab"; exit 1 ;;
esac
UPD=~/storage/downloads/OpenSight-update.zip
if [ -f "$UPD" ]; then
  scp -i $KEY "$UPD" $VPS:/tmp/opensight_update.zip
  ssh -i $KEY $VPS "cd ~/apps/opensight && git add -A && (git commit -qm 'Backup before update' || true) && unzip -oq /tmp/opensight_update.zip && rm /tmp/opensight_update.zip && chmod +x gradlew && git add -A && (git commit -qm 'Update from phone' || true) && git log -1 --oneline"
  rm "$UPD"
fi
ssh -i $KEY $VPS "cd ~/apps/opensight && ./gradlew --no-daemon $T > ~/opensight_last_build.log 2>&1 && echo BUILD OK || { grep -E '^e:|What went wrong|FAILED|error:' ~/opensight_last_build.log | head -40; exit 1; }"
OUT=~/storage/downloads/OpenSight_${KIND}_$(date +%Y%m%d_%H%M).$E
scp -i $KEY $VPS:apps/opensight/$F "$OUT"
echo "$OUT"
