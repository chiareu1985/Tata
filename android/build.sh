#!/bin/bash
# Construiește ghezli.apk. Cere ANDROID_HOME (build-tools 35, platforma 35) și KEYSTORE (cheia de semnare, nu se pune în git).
set -euo pipefail
cd "$(dirname "$0")"
BT=$ANDROID_HOME/build-tools/35.0.0; JAR=$ANDROID_HOME/platforms/android-35/android.jar
VER=${VER:-1}; O=build; rm -rf $O; mkdir -p $O/assets $O/cls
cp ../cuvinte.js fonts/*.ttf $O/assets/
python3 - <<'P'
import re
s=open('../index.html').read()
css='<style>'+''.join(f'@font-face{{font-family:"Baloo 2";font-weight:{w};src:url(baloo-{w}.ttf)}}' for w in (500,700,800))+'</style>'
s,n=re.subn(r'<link rel="stylesheet" href="https://fonts[^>]*>',css,s); assert n==1
open('build/assets/index.html','w').write(s)
P
$BT/aapt2 compile --dir res -o $O/res.zip
$BT/aapt2 link -o $O/a.apk -I $JAR --manifest AndroidManifest.xml -A $O/assets --min-sdk-version 26 --target-sdk-version 34 --version-code $VER --version-name 1.$VER $O/res.zip
javac -nowarn --release 11 -cp $JAR -d $O/cls java/ro/ghezli/*.java
$BT/d8 --release --min-api 26 --lib $JAR --output $O $O/cls/ro/ghezli/*.class
(cd $O && zip -qj a.apk classes.dex)
$BT/zipalign -f 4 $O/a.apk $O/b.apk
$BT/apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYPASS --out ghezli.apk $O/b.apk
echo gata: android/ghezli.apk
