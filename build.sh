#!/bin/sh
# سكربت بناء simpleTR بدون Gradle. يحتاج: JDK 17 + zip + Android SDK build-tools + platform
set -e
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls "$SDK"/platforms/*/android.jar | sort -V | tail -1)
echo "build-tools: $BT"
echo "android.jar: $JAR"

rm -rf build && mkdir -p build/classes build/dex

echo "[1/6] تجميع الموارد"
"$BT/aapt2" compile --dir res -o build/res.zip

echo "[2/6] ربط الموارد والمانيفست"
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip

echo "[3/6] تجميع Java"
javac -encoding UTF-8 -Xlint:-options --release 8 -classpath "$JAR" -d build/classes $(find src -name '*.java')

# JDK 21 يكتب MethodParameters بأسماء فارغة للكلاسات المجهولة فيُسقط D8 (8.2.x) بـ NPE؛ نحذفه قبل التحويل
mkdir -p build/tools
javac -encoding UTF-8 -Xlint:-options -d build/tools tools/StripMP.java
java -cp build/tools StripMP build/classes

echo "[4/6] تحويل إلى dex"
"$BT/d8" --lib "$JAR" --min-api 24 --output build/dex $(find build/classes -name '*.class')

echo "[5/6] إضافة dex والمكتبات الأصلية إلى APK"
(cd build/dex && zip -q ../base.apk classes.dex)
if [ -d "libs" ]; then
  (cd libs && zip -qr ../build/base.apk lib)
fi
"$BT/zipalign" -f -p 4 build/base.apk build/aligned.apk

echo "[6/6] التوقيع"
PERSIST_KS="$HOME/.simpletr_debug.keystore"
if [ -n "$KEYSTORE" ] && [ -f "$KEYSTORE" ]; then
  KS="$KEYSTORE"
elif [ -f "./debug.keystore" ]; then
  KS="./debug.keystore"
elif [ -f "$PERSIST_KS" ]; then
  KS="$PERSIST_KS"
elif [ -f "$HOME/.android/debug.keystore" ]; then
  KS="$HOME/.android/debug.keystore"
else
  KS="$PERSIST_KS"
  keytool -genkeypair -keystore "$KS" -storepass android \
    -keypass android -alias key -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=simpleTR" >/dev/null 2>&1
fi
[ "$KS" != "$PERSIST_KS" ] && cp -f "$KS" "$PERSIST_KS" 2>/dev/null || true
[ "$KS" != "./debug.keystore" ] && cp -f "$KS" "./debug.keystore" 2>/dev/null || true

ALIAS=$(keytool -list -v -keystore "$KS" -storepass android 2>/dev/null | grep -m1 "Alias name:" | sed 's/Alias name: //')
[ -z "$ALIAS" ] && ALIAS="key"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias "$ALIAS" --ks-pass pass:android --out simpleTR.apk build/aligned.apk

echo "تم البناء بنجاح: $(pwd)/simpleTR.apk"
echo "مفتاح التوقيع: $KS"
"$BT/apksigner" verify --print-certs simpleTR.apk 2>/dev/null | grep -m1 "Signer #1 certificate SHA-256" || true
