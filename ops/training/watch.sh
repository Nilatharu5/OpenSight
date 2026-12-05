#!/usr/bin/env bash
set -uo pipefail
K=nilakshi20lakshan14/opensight-yolo26n-train
OUT=/home/ec2-user/opensight_models
KG=/home/ec2-user/kaggle-venv/bin/kaggle
[ -f $OUT/.done ] && exit 0
S=$($KG kernels status $K 2>&1)
echo "$(date '+%F %T') $S" >> $OUT/status.log
if echo "$S" | grep -qi complete; then
  $KG kernels output $K -p $OUT/latest >> $OUT/status.log 2>&1 && touch $OUT/.done
elif echo "$S" | grep -qiE 'error|cancel'; then
  $KG kernels output $K -p $OUT/failed >> $OUT/status.log 2>&1
  touch $OUT/.done
fi
