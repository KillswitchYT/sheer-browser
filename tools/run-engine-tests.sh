#!/usr/bin/env bash
# Compiles the pure logic (palettes and the address bar) and runs tools/EngineTest.kt on a plain JVM. Needs kotlinc 2.x and a JDK.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); (cd "$ROOT" && python3 tools/settings_index.py --check) || { echo "Run: python3 tools/settings_index.py --kotlin"; exit 1; }
SRC=$ROOT/app/src/main/java/com/killswitch/sheer; T=${TMPDIR:-/tmp}/sheer-engine
rm -rf "$T"; mkdir -p "$T/out"
JARS=/usr/share/java/bcprov.jar:/usr/share/java/json-android.jar   # apt: libbcprov-java libandroid-json-org-java
# The MP3 encoder is Java, so it is compiled first.
mkdir -p "$T/lame" && javac -nowarn -d "$T/lame" $(find "$ROOT/app/src/main/java/net" -name '*.java') || exit 1
JARS=$JARS:$T/lame
kotlinc -nowarn -cp "$JARS" -d "$T/out" "$SRC/Palettes.kt" "$SRC/NetChoices.kt" "$SRC/ui/SettingsIndex.kt" "$SRC/ui/SettingsSearch.kt" "$SRC/UrlInput.kt" "$SRC/Patch.kt" "$SRC/Hls.kt" "$SRC/MediaName.kt" "$SRC/GoogleTranslate.kt" "$SRC/Segmented.kt" "$SRC/Parts.kt" "$SRC/Chunked.kt" "$SRC/Direct.kt" "$SRC/Dash.kt" "$SRC/DownloadRules.kt" "$SRC/AudioFormats.kt" "$SRC/BwCose.kt" "$SRC/GhRelease.kt" "$SRC/PasswordGen.kt" "$SRC/BwCrypto.kt" "$SRC/BwApi.kt" "$SRC/BwVault.kt" "$SRC/FirefoxImport.kt" "$SRC/DateTimeLogic.kt" "$SRC/SiteRules.kt" "$SRC/TabOrg.kt" "$SRC/LoginCsv.kt" "$SRC/CustomEngines.kt" "$SRC/AutofillCodec.kt" "$SRC/TorRoute.kt" "$SRC/OwnNet.kt" "$SRC/DataExportFormat.kt" "$SRC/SettingsCodec.kt" "$SRC/ImportPack.kt" "$ROOT/tools/BwVectors.kt" "$ROOT/tools/BwTest.kt" "$ROOT/tools/DateTest.kt" "$ROOT/tools/SiteTest.kt" "$ROOT/tools/TabTest.kt" "$ROOT/tools/AutofillTest.kt" "$ROOT/tools/ExportTest.kt" "$ROOT/tools/ImportTest.kt" "$ROOT/tools/EngineTest.kt"
KLIB=$(dirname "$(readlink -f "$(command -v kotlinc)")")/../lib/kotlin-stdlib.jar
java -cp "$T/out:$KLIB:$JARS" EngineTestKt
