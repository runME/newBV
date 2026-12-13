#!/usr/bin/env/bash
# 在真机 / 盒子上重新录制 Baseline Profile，产出 app/src/main/baseline-prof.txt。
#
# 为什么要真机录：ART 只在真实跑过的方法上记剖面。Android 9 的盒子 `cmd package dump-profiles`
# 直接导出可读文本，`adb root` 后非 debuggable 的包也能导；不依赖 Macrobenchmark 与模拟器。
#
# 用法（仓库根目录）：
#     ./gradlew assembleDebug assemblePreview          # 前者用来录，后者的 mapping 用来过滤
#     adb install -r app/build/outputs/apk/debug/*.apk
#     SERIAL=<盒子的 IP>:5555 tools/baseline-profile/record.sh
#
# 录制用的是未混淆的 debug 包：规则里是原始类名，R8 在构建 release 时按 mapping 重映射；
# 再用同源码的 preview（混淆）mapping 过滤一遍，只留 release 里真实存在的方法。
#
# 流程：清空剖面并取消 AOT → 冷启动若干次 + 走一遍常用路径（首页滚动、切 Tab、进详情、
# 播放、seek、暂停、返回）→ 导出剖面 → 转规则 → 过滤 → 写文件。
# 路径只是为了让剖面覆盖得更全，按键序列和界面不再对应时结果仍然有效，只是覆盖面变小。
# 录完务必用 `./gradlew assemblePreview` 装回混淆包实测冷启动，确认规则进了 APK：
#     unzip -l <apk> | grep dexopt/baseline.prof
set -euo pipefail

SERIAL="${SERIAL:?需要 SERIAL=<adb 设备序列号>}"
PKG="${PKG:-dev.frost819.newbv.debug}"
ACTIVITY="${ACTIVITY:-$PKG/dev.frost819.newbv.app.MainActivity}"
COLD_STARTS="${COLD_STARTS:-4}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
MAPPING="$ROOT/app/build/outputs/mapping/preview/mapping.txt"
OUT="${OUT:-$ROOT/app/src/main/baseline-prof.txt}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

ADB=(adb -s "$SERIAL")
key() { "${ADB[@]}" shell input keyevent "$1"; }
remote_profile="/data/misc/profman/$PKG-primary.prof.txt"

[ -f "$MAPPING" ] || { echo "找不到 $MAPPING，先跑 ./gradlew assemblePreview" >&2; exit 1; }

echo "== 清空剖面并取消 AOT，从零开始录"
"${ADB[@]}" shell cmd package compile -c -m verify -f "$PKG" >/dev/null
"${ADB[@]}" shell rm -f "$remote_profile"
"${ADB[@]}" shell input keyevent KEYCODE_WAKEUP

echo "== 冷启动 $COLD_STARTS 次（每次留足时间让 ART 把剖面落盘）"
for _ in $(seq 1 "$COLD_STARTS"); do
    "${ADB[@]}" shell am force-stop "$PKG"
    sleep 2
    "${ADB[@]}" shell am start -W -n "$ACTIVITY" | tr -d '\r' | grep TotalTime || true
    sleep 12
done

echo "== 常用路径"
key KEYCODE_DPAD_DOWN; sleep 1
key KEYCODE_DPAD_CENTER; sleep 10            # 进详情
key KEYCODE_DPAD_CENTER; sleep 30            # 播放
key KEYCODE_DPAD_RIGHT; sleep 1; key KEYCODE_DPAD_RIGHT; sleep 8
key KEYCODE_MEDIA_PLAY_PAUSE; sleep 3; key KEYCODE_MEDIA_PLAY_PAUSE; sleep 10
key KEYCODE_MENU; sleep 6; key KEYCODE_BACK; sleep 3
key KEYCODE_BACK; sleep 6                    # 退出播放器
key KEYCODE_DPAD_DOWN; sleep 1; key KEYCODE_DPAD_DOWN; sleep 4
key KEYCODE_BACK; sleep 6                    # 回首页
key KEYCODE_DPAD_UP; key KEYCODE_DPAD_UP; sleep 1
key KEYCODE_DPAD_RIGHT; sleep 10             # 切到相邻 Tab
for _ in $(seq 1 10); do key KEYCODE_DPAD_DOWN; sleep 0.7; done
sleep 3
for _ in $(seq 1 10); do key KEYCODE_DPAD_UP; sleep 0.4; done
key KEYCODE_DPAD_LEFT; sleep 8
"${ADB[@]}" shell am force-stop "$PKG"

echo "== 导出剖面"
"${ADB[@]}" shell cmd package dump-profiles "$PKG" >/dev/null
"${ADB[@]}" pull "$remote_profile" "$WORK/profile.txt" >/dev/null
wc -l "$WORK/profile.txt"

echo "== 转规则并按 mapping 过滤"
python3 "$ROOT/tools/baseline-profile/art_profile_to_rules.py" "$WORK/profile.txt" "$WORK/rules.txt"
python3 "$ROOT/tools/baseline-profile/filter_rules_by_r8_mapping.py" \
    "$WORK/rules.txt" "$MAPPING" "$WORK/filtered.txt"
mv "$WORK/filtered.txt" "$OUT"
echo "已写入 $OUT（$(wc -l < "$OUT" | tr -d ' ') 行）"
