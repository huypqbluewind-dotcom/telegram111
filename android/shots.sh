# Chụp widget với số giả trên máy ảo. Không mở app web, không gọi Meta.
mkdir -p shots; P=vn.adsoptimizer.app
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
for n in yes; do
  adb shell cmd uimode night $n; sleep 2
  for g in 0 1; do
    adb shell am force-stop $P; adb shell am start -W -n $P/.PreviewActivity --ei page $g; sleep 3
    adb exec-out screencap -p > shots/w_${n}_$g.png
  done
done
adb shell am start -W -n $P/.PickActivity --ei appWidgetId 5; sleep 3; adb exec-out screencap -p > shots/pick.png
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
# Chạy ngầm trọn đường với Meta giả, app không mở trên màn hình
adb shell am force-stop $P; adb shell am start -W -n $P/.PreviewActivity --ez job true; adb shell input keyevent HOME; sleep 45
adb shell am start -W -n $P/.PreviewActivity --ez result true; sleep 2; adb shell input keyevent HOME
adb shell cmd statusbar expand-notifications; sleep 3; adb shell input tap 953 643; sleep 2; adb exec-out screencap -p > shots/pick.png; adb shell cmd statusbar collapse
adb shell dumpsys alarm | grep -A3 "vn.adsoptimizer.app.MORNING" | grep origWhen | cut -c1-120 > shots/inst.txt
adb shell am start -W -n $P/.PreviewActivity --ez install true; sleep 12; adb exec-out screencap -p > shots/w_yes_0.png; adb shell input keyevent BACK; sleep 1
# Mở app khi mất mạng: phải hiện từ bản lưu (không có mạng nên không có dữ liệu thật trong ảnh)
adb shell cmd connectivity airplane-mode enable; sleep 4; adb shell am start -W -n $P/.MainActivity; sleep 12; adb exec-out screencap -p > shots/w_yes_1.png
adb logcat -d -s ADSTEST AndroidRuntime:E chromium:E AdsOptimizer > shots/log.txt
cat shots/log.txt; sed "s/^/INST: /" shots/inst.txt
# In ảnh ghép (số giả) ra nhật ký để xem lại được
sudo apt-get install -y -qq imagemagick >/dev/null 2>&1
montage shots/w_yes_0.png shots/w_yes_1.png shots/pick.png -tile 3x1 -geometry 800x+6+0 -quality 72 shots/all.jpg
base64 -w 800 shots/all.jpg | sed 's/^/SHOT:/'
exit 0
