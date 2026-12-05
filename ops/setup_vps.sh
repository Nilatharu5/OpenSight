#!/usr/bin/env bash
set -euo pipefail
U=ec2-user
H=/home/$U
APP=$H/apps/opensight
KS=$H/keystores/opensight
SRC=/tmp/opensight_src
SDK=/opt/android-sdk
say(){ echo "== $*"; }
pkg(){ if command -v apt-get >/dev/null; then DEBIAN_FRONTEND=noninteractive apt-get install -y "$@"; else dnf install -y "$@"; fi; }

[ "$(id -u)" = 0 ] || { echo "run with sudo"; exit 1; }

say "Java"
if ! java -version 2>&1 | grep -q '"21'; then
  pkg openjdk-21-jdk-headless || pkg java-21-openjdk-devel
fi
JH=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")

say "Android SDK"
if [ ! -x $SDK/cmdline-tools/latest/bin/sdkmanager ]; then
  mkdir -p $SDK/cmdline-tools && cd /tmp
  curl -fsSLo clt.zip https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
  rm -rf clt && unzip -q clt.zip -d clt && rm -rf $SDK/cmdline-tools/latest && mv clt/cmdline-tools $SDK/cmdline-tools/latest
fi
yes | JAVA_HOME=$JH $SDK/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK --licenses >/dev/null || true
JAVA_HOME=$JH $SDK/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK "platforms;android-36" "build-tools;36.0.0" "platform-tools" >/dev/null
chown -R $U:$U $SDK

say "Tools"
command -v git >/dev/null || pkg git
command -v unzip >/dev/null || pkg unzip
if ! command -v gh >/dev/null; then
  if command -v apt-get >/dev/null; then
    curl -fsSL https://cli.github.com/packages/githubcli-archive-keyring.gpg -o /usr/share/keyrings/githubcli-archive-keyring.gpg
    echo "deb [arch=$(dpkg --print-architecture) signed-by=/usr/share/keyrings/githubcli-archive-keyring.gpg] https://cli.github.com/packages stable main" > /etc/apt/sources.list.d/github-cli.list
    apt-get update -qq
    pkg gh
  else
    dnf config-manager --add-repo https://cli.github.com/packages/rpm/gh-cli.repo
    dnf install -y gh
  fi
fi

say "Workspace $APP"
mkdir -p $APP
if [ -d $SRC ]; then
  cp -a $SRC/. $APP/
  rm -rf $SRC
fi
echo "sdk.dir=$SDK" > $APP/local.properties
KEYF=/etc/opensight-photos.env
if [ ! -f $KEYF ]; then
  K=$(head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 40)
  printf 'UPLOAD_KEY=%s\nDATA_DIR=%s/opensight_photos\nPORT=8096\n' "$K" $H > $KEYF
  chmod 600 $KEYF
fi
grep '^UPLOAD_KEY=' $KEYF | cut -d= -f2 > $APP/app/opensight_upload_key.txt
chmod 600 $APP/app/opensight_upload_key.txt
chmod +x $APP/gradlew
chown -R $U:$U $H/apps
cd $APP
if [ ! -d .git ]; then
  sudo -u $U git init -q -b main
  sudo -u $U git config user.name "OpenSight"
  sudo -u $U git config user.email "opensight@users.noreply.github.com"
fi
sudo -u $U git add -A
sudo -u $U git commit -qm "OpenSight source update" || true

say "Upload key $KS"
mkdir -p $KS
if [ ! -f $KS/upload.jks ]; then
  P=$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)
  $JH/bin/keytool -genkeypair -v -keystore $KS/upload.jks -alias opensight_upload -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$P" -keypass "$P" -dname "CN=OpenSight, O=OpenSight, C=LK" >/dev/null 2>&1
  printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=opensight_upload\nkeyPassword=%s\n' $KS/upload.jks "$P" "$P" > $KS/keystore.properties
  $JH/bin/keytool -list -v -keystore $KS/upload.jks -storepass "$P" | grep -E 'SHA1:' | awk '{print $2}' > $KS/expected_sha1.txt
fi
cp $KS/keystore.properties $APP/keystore.properties
chown -R $U:$U $KS $APP/keystore.properties
chmod 700 $KS; chmod 600 $KS/* $APP/keystore.properties
tar -czf $H/opensight_keystore_backup.tgz -C $KS .
chown $U:$U $H/opensight_keystore_backup.tgz; chmod 600 $H/opensight_keystore_backup.tgz

say "Photo receiver"
mkdir -p /opt/opensight-photos $H/opensight_photos
cp $APP/ops/photo_receiver.py /opt/opensight-photos/receiver.py
chown -R $U:$U /opt/opensight-photos $H/opensight_photos
cat > /etc/systemd/system/opensight-photos.service <<UNIT
[Unit]
Description=OpenSight photo receiver
After=network-online.target
[Service]
User=$U
EnvironmentFile=$KEYF
ExecStart=/usr/bin/python3 /opt/opensight-photos/receiver.py
Restart=always
RestartSec=5
[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now opensight-photos
systemctl restart opensight-photos
NG=$(grep -l 'ondangerousground/panel' -r /etc/nginx 2>/dev/null | head -1 || true)
if [ -n "$NG" ] && ! grep -q 'opensight/upload' "$NG"; then
  cp "$NG" /tmp/nginx_before_opensight.conf
  LINE=$(grep -n 'location .*ondangerousground/panel' "$NG" | head -1 | cut -d: -f1)
  sed -i "$((LINE-1))r /dev/stdin" "$NG" <<'LOC'
    location = /opensight/upload {
        client_max_body_size 10m;
        proxy_pass http://127.0.0.1:8096;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_read_timeout 60s;
    }
LOC
  if nginx -t 2>/dev/null; then systemctl reload nginx; echo "nginx route added"; else cp /tmp/nginx_before_opensight.conf "$NG"; echo "nginx test failed, restored"; fi
fi
C=$(curl -s -o /dev/null -w '%{http_code}' -X POST https://deltaproduction.me/opensight/upload || true)
echo "receiver check (403 expected): $C"

say "Model training on Kaggle"
mkdir -p $H/opensight_models
rm -f $H/opensight_models/.done
chown -R $U:$U $H/opensight_models
if sudo -u $U $H/kaggle-venv/bin/kaggle kernels push -p $APP/ops/training; then
  echo "*/20 * * * * $U bash $APP/ops/training/watch.sh" > /etc/cron.d/opensight-train
  chmod 644 /etc/cron.d/opensight-train
  echo "Training started. Results will land in $H/opensight_models/latest"
else
  echo "Kaggle push failed"
fi

say "GitHub"
sudo -u $U gh auth status >/dev/null 2>&1 || sudo -u $U gh auth login -h github.com -p https -w
sudo -u $U bash $APP/ops/github_publish.sh || echo "GitHub publish failed"

say "Done"
