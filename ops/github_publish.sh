#!/usr/bin/env bash
set -euo pipefail
APP=/home/ec2-user/apps/opensight
cd $APP
if [ ! -f LICENSE ]; then
  gh api /licenses/agpl-3.0 -q .body > LICENSE
  git add LICENSE && git commit -qm "Add AGPL-3.0 license"
fi
for f in keystore.properties app/opensight_upload_key.txt local.properties; do
  git ls-files --error-unmatch "$f" >/dev/null 2>&1 && { echo "secret file tracked: $f"; exit 1; }
done
OWNER=$(gh api user -q .login)
if ! gh repo view "$OWNER/OpenSight" >/dev/null 2>&1; then
  gh repo create "$OWNER/OpenSight" --public --description "Open source Android assistant for blind and low vision users: object detection, face recognition and guidance" --source . --remote origin --push
else
  git remote get-url origin >/dev/null 2>&1 || git remote add origin "https://github.com/$OWNER/OpenSight.git"
  gh auth setup-git
  git push -u origin main
fi
echo "https://github.com/$OWNER/OpenSight"
