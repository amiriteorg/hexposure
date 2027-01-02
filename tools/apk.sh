#!/bin/sh
# Builds the app. The engine must be there first: tools/build-native.sh android (or emulator), here or on a server.
#   HOST=root@server tools/apk.sh phone      builds the engine on a server, then the APK here
#   tools/apk.sh emulator                    uses the engine that is already in out/
set -e
cd "$(dirname "$0")/.."
case "$1" in
  phone) MODE=android; ABI=arm64-v8a; FLAVOR=phone; TASK=assemblePhoneRelease ;;
  emulator) MODE=emulator; ABI=x86_64; FLAVOR=emulator; TASK=assembleEmulatorDebug ;;
  *) sed -n 2,5p "$0"; exit 2 ;;
esac
if [ -n "$HOST" ]; then
  tools/remote.sh tools/build-native.sh $MODE > /dev/null
  mkdir -p out/$ABI
  rsync -a "$HOST:/opt/hexposure/src/$(ssh "$HOST" "cd /opt/hexposure/src && find . -type d -name $ABI -path '*out*' | head -1")/" "out/$ABI/"
fi
ls out/$ABI/libhexposure.so > /dev/null
[ "$ABI" != arm64-v8a ] || [ -f out/$ABI/libgravenwords.so ] || tools/build-words.sh android
mkdir -p app/src/$FLAVOR/jniLibs/$ABI
rsync -a --delete out/$ABI/ app/src/$FLAVOR/jniLibs/$ABI/
./gradlew -q :core:test :app:$TASK
find app/build/outputs/apk -name '*.apk' -newer out/$ABI/libhexposure.so -exec ls -l {} \;
