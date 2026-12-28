# Chụp widget với số giả trên máy ảo. Không mở app web, không gọi Meta.
mkdir -p shots; P=vn.adsoptimizer.app
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
for n in no yes; do
  adb shell cmd uimode night $n; sleep 2
  for g in 0 1; do
    adb shell am force-stop $P; adb shell am start -W -n $P/.PreviewActivity --ei page $g; sleep 3
    adb exec-out screencap -p > shots/w_${n}_$g.png
  done
done
adb shell am start -W -n $P/.PickActivity --ei appWidgetId 5; sleep 3; adb exec-out screencap -p > shots/pick.png
adb logcat -d -s ADSTEST AndroidRuntime:E > shots/log.txt
cat shots/log.txt
exit 0
