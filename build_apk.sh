#!/bin/bash
# usage: build_apk.sh <project dir> <output apk>
set -euo pipefail
P=$1; OUT=$2
JAR=${ANDROID_JAR:-$HOME/sdk/android34.jar}  # Android 34 platform android.jar
BT=/usr/lib/android-sdk/build-tools/debian
KS=${KEYSTORE:-$(dirname "$0")/kidtracker.keystore}  # signing key, kept out of git
W=$(mktemp -d)
mkdir -p $W/gen $W/classes
ASSETS=""; [ -d $P/assets ] && ASSETS="-A $P/assets"
aapt package -f -M $P/AndroidManifest.xml -S $P/res $ASSETS -I $JAR -J $W/gen -F $W/unsigned.apk
javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath $JAR -d $W/classes \
  $(find $P/src $W/gen -name '*.java')
java -jar $BT/lib/dx.jar --dex --min-sdk-version=26 --output=$W/classes.dex $W/classes
(cd $W && aapt add unsigned.apk classes.dex >/dev/null)
zipalign -f -p 4 $W/unsigned.apk $W/aligned.apk
apksigner sign --ks $KS --ks-pass pass:kidtracker --key-pass pass:kidtracker --out $OUT $W/aligned.apk
rm -rf $W
echo "built $OUT"
