#!/usr/bin/env bash
# Сборка DeepDim без Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
#
# Подпись: ключ и пароли НЕ хранятся в репозитории. Скрипт берёт их из
# переменных окружения или из ~/.gradle/gradle.properties (те же имена, что
# у Gradle-сборки):
#   DEEPDIM_KEYSTORE_FILE      путь к существующему keystore (по умолчанию keystore/deepdim.jks)
#   DEEPDIM_KEYSTORE_PASSWORD  пароль keystore (обязателен)
#   DEEPDIM_KEY_ALIAS          alias ключа (по умолчанию deepdim)
#   DEEPDIM_KEY_PASSWORD       пароль ключа (по умолчанию = паролю keystore)
# Если ключа нет, скрипт падает с ошибкой и НЕ создаёт новый: APK с другим
# ключом не встанет поверх установленного приложения.
#
#   ./tools/build_apk.sh             подписанный release-APK
#   ./tools/build_apk.sh --unsigned  только выровненный неподписанный APK (проверка сборки)
set -euo pipefail

UNSIGNED=0
for arg in "$@"; do
    case "$arg" in
        --unsigned) UNSIGNED=1 ;;
        -h|--help)
            sed -n '2,17p' "$0"
            exit 0
            ;;
        *)
            echo "Неизвестный аргумент: $arg" >&2
            exit 2
            ;;
    esac
done

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
BT="$SDK/build-tools/37.0.0"
PLATFORM="$SDK/platforms/android-37.0/android.jar"
AAPT2="$BT/aapt2"
D8="$BT/d8"
ZIPALIGN="$BT/zipalign"
APKSIGNER="$BT/apksigner"

MANIFEST="$ROOT/app/src/main/AndroidManifest.xml"
RES="$ROOT/app/src/main/res"
SRC="$ROOT/app/src/main/java"
OUT="$ROOT/build"
MIN_SDK="26"
TARGET_SDK="37"

# --- версия: единственный источник — version.properties ---------------------
read_prop() {
    # $1 — файл, $2 — ключ. Печатает значение или пустую строку.
    [ -f "$1" ] || return 0
    awk -F= -v key="$2" '
        $0 ~ /^[[:space:]]*#/ { next }
        { k = $1; gsub(/^[[:space:]]+|[[:space:]]+$/, "", k) }
        k == key { sub(/^[^=]*=/, ""); gsub(/^[[:space:]]+|[[:space:]]+$/, ""); print; exit }
    ' "$1"
}

VERSION_FILE="$ROOT/version.properties"
VERSION_NAME="$(read_prop "$VERSION_FILE" VERSION_NAME)"
VERSION_CODE="$(read_prop "$VERSION_FILE" VERSION_CODE)"
if [ -z "$VERSION_NAME" ] || [ -z "$VERSION_CODE" ]; then
    echo "Нет VERSION_NAME/VERSION_CODE в $VERSION_FILE" >&2
    exit 1
fi

# --- подпись: env, затем ~/.gradle/gradle.properties ------------------------
GRADLE_PROPS="${GRADLE_USER_HOME:-$HOME/.gradle}/gradle.properties"
secret() {
    local name="$1" value
    value="${!name:-}"
    if [ -z "$value" ]; then
        value="$(read_prop "$GRADLE_PROPS" "$name")"
    fi
    printf '%s' "$value"
}

KEYSTORE=""
KS_PASS=""
KS_ALIAS=""
KEY_PASS=""
if [ "$UNSIGNED" -eq 0 ]; then
    KEYSTORE="$(secret DEEPDIM_KEYSTORE_FILE)"
    KEYSTORE="${KEYSTORE:-$ROOT/keystore/deepdim.jks}"
    case "$KEYSTORE" in
        "~/"*) KEYSTORE="$HOME/${KEYSTORE#\~/}" ;;
    esac
    KS_PASS="$(secret DEEPDIM_KEYSTORE_PASSWORD)"
    KS_ALIAS="$(secret DEEPDIM_KEY_ALIAS)"
    KS_ALIAS="${KS_ALIAS:-deepdim}"
    KEY_PASS="$(secret DEEPDIM_KEY_PASSWORD)"
    KEY_PASS="${KEY_PASS:-$KS_PASS}"

    if [ ! -f "$KEYSTORE" ]; then
        cat >&2 <<EOF
Ошибка: release-keystore не найден: $KEYSTORE
Новый ключ НЕ создаётся: APK с другим ключом не встанет поверх установленного.
Укажите путь к существующему ключу в DEEPDIM_KEYSTORE_FILE (env или $GRADLE_PROPS)
или соберите проверочный APK без подписи: $0 --unsigned
EOF
        exit 1
    fi
    if [ -z "$KS_PASS" ]; then
        cat >&2 <<EOF
Ошибка: не задан пароль keystore.
Задайте DEEPDIM_KEYSTORE_PASSWORD (и при необходимости DEEPDIM_KEY_ALIAS,
DEEPDIM_KEY_PASSWORD) в переменных окружения или в $GRADLE_PROPS.
EOF
        exit 1
    fi
fi

for tool in "$AAPT2" "$D8" "$ZIPALIGN" "$APKSIGNER" "$PLATFORM"; do
    if [ ! -e "$tool" ]; then
        echo "Не найден: $tool" >&2
        exit 1
    fi
done

command -v javac >/dev/null || { echo "Нет javac" >&2; exit 1; }
command -v zip >/dev/null || { echo "Нет zip" >&2; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/compiled"

echo "[1/7] aapt2 compile"
"$AAPT2" compile --dir "$RES" -o "$OUT/compiled/res.zip"

# Gradle задаёт package через namespace, поэтому для ручной сборки
# подставляем package в копию манифеста. awk вместо GNU sed: работает и на macOS.
awk '!done && /<manifest / { sub(/<manifest /, "<manifest package=\"com.deepdim\" "); done = 1 } { print }' \
    "$MANIFEST" > "$OUT/AndroidManifest.xml"

echo "[2/7] aapt2 link"
"$AAPT2" link \
    -o "$OUT/unaligned.apk" \
    -I "$PLATFORM" \
    --manifest "$OUT/AndroidManifest.xml" \
    --java "$OUT/gen" \
    --min-sdk-version "$MIN_SDK" \
    --target-sdk-version "$TARGET_SDK" \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    --auto-add-overlay \
    "$OUT/compiled/res.zip"

echo "[3/7] javac"
find "$SRC" -name '*.java' > "$OUT/sources.txt"
find "$OUT/gen" -name '*.java' >> "$OUT/sources.txt"
javac --release 17 \
    -encoding UTF-8 \
    -Xlint:-options \
    -classpath "$PLATFORM" \
    -d "$OUT/classes" \
    @"$OUT/sources.txt"

echo "[4/7] d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$D8" --release --min-api "$MIN_SDK" --lib "$PLATFORM" \
    --output "$OUT/dex" \
    @"$OUT/classes.txt"

echo "[5/7] упаковка classes.dex"
(cd "$OUT/dex" && zip -q -X "$OUT/unaligned.apk" classes.dex)

echo "[6/7] zipalign"
"$ZIPALIGN" -f 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

if [ "$UNSIGNED" -eq 1 ]; then
    FINAL="$ROOT/DeepDim-${VERSION_NAME}-unsigned.apk"
    cp "$OUT/aligned.apk" "$FINAL"
    echo "[7/7] подпись пропущена (--unsigned)"
    echo
    echo "Готово: $FINAL ($(du -h "$FINAL" | cut -f1)) — не подписан, для установки не годится"
    exit 0
fi

echo "[7/7] подпись"
FINAL="$ROOT/DeepDim-${VERSION_NAME}.apk"
# Пароли передаются через переменные окружения, а не в командной строке
# (её видно в списке процессов).
DEEPDIM_KS_PASS="$KS_PASS" DEEPDIM_KEY_PASS="$KEY_PASS" "$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KS_ALIAS" \
    --ks-pass env:DEEPDIM_KS_PASS \
    --key-pass env:DEEPDIM_KEY_PASS \
    --out "$FINAL" \
    "$OUT/aligned.apk"

"$APKSIGNER" verify --verbose --print-certs "$FINAL"

SIZE="$(du -h "$FINAL" | cut -f1)"
echo
echo "Готово: $FINAL ($SIZE)"
echo "Установка: adb install -r \"$FINAL\""
