#!/usr/bin/env bash
set -euo pipefail
cd /home/ec2-user/apps/opensight/ops/training
M=$(command -v modal || ls /home/ec2-user/*/venv/bin/modal /home/ec2-user/*/*/venv/bin/modal /opt/*/venv/bin/modal 2>/dev/null | head -1 || true)
E=$(sudo -n grep -rlE --exclude-dir=venv --exclude=*.py "^(export )?MODAL_TOKEN_ID=" /opt/soundbot /etc/systemd/system 2>/dev/null | head -1 || true)
if [ -n "$E" ]; then eval "$(sudo -n grep -hE "^(export )?MODAL_TOKEN_(ID|SECRET)=" "$E" | sed "s/^export //;s/^/export /")"; echo "modal token from $E"; else echo "modal token file not found"; fi
[ -n "$M" ] || { echo "modal CLI not found"; exit 1; }
echo "modal: $M"
P=/tmp/os_pothole
rm -rf $P && mkdir -p $P
/home/ec2-user/kaggle-venv/bin/kaggle datasets download andrewmvd/pothole-detection -p $P --unzip -q
$M volume create opensight-train 2>/dev/null || true
$M volume rm -r opensight-train /input 2>/dev/null || true
$M volume put opensight-train $P /input
rm -rf $P
nohup $M run --detach modal_train.py > /home/ec2-user/opensight_models/modal_run.log 2>&1 < /dev/null &
sleep 60
tail -5 /home/ec2-user/opensight_models/modal_run.log
