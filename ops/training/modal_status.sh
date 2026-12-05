#!/usr/bin/env bash
M=$(command -v modal || ls /home/ec2-user/*/venv/bin/modal /home/ec2-user/*/*/venv/bin/modal /opt/*/venv/bin/modal 2>/dev/null | head -1 || true)
export MODAL_CONFIG_PATH=/home/ec2-user/.modal.toml
export MODAL_PROFILE=nilatharu5
grep -E "Epoch|all |EXPORTED|Error|error|done|chosen|Traceback" /home/ec2-user/opensight_models/modal_run.log | tail -6
$M app list 2>/dev/null | grep -i opensight
if $M volume ls opensight-train /out 2>/dev/null | grep -q tflite; then
  rm -rf /home/ec2-user/opensight_models/latest && mkdir -p /home/ec2-user/opensight_models/latest
  $M volume get opensight-train /out/ /home/ec2-user/opensight_models/latest/ --force >/dev/null 2>&1
  ls /home/ec2-user/opensight_models/latest
fi
