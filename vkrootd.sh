#!/system/bin/sh
# vkrootd.sh —— 极米语音输入法的 root 常驻小服务
#
# 目的：App 和 PC 脚本都不再调 su（每调一次 KingUser 就弹 "已允许 控制台程序 获取权限"），
#      改成"写请求文件 -> 本服务执行 -> 写回结果"。本服务由 init 以 root 拉起，不需要 su。
#
# 请求文件（一行，动作名）：App 写在 /data/data/com.xgimiZ4xp.voiceime/files/vkreq.<n>
#                          PC  写在 /data/local/tmp/vkreq.<n>
# 结果文件：同名加 .res
# 动作：off on acc accget imevoice imekey mode0 mode1 stat
# 注意：本机 /system/bin 里没有 echo/head/sleep/rm/chmod，统一借 busybox。

APPDIR=/data/data/com.xgimiZ4xp.voiceime/files
TMPDIR=/data/local/tmp
BB=/system/bin/busybox

do_cmd() {
  case "$1" in
    off)      /system/bin/pm disable com.xgimi.duertts ;;
    on)       /system/bin/sh $TMPDIR/vksys_on.sh ;;
    acc)      /system/bin/sh $TMPDIR/vkacc.sh ;;
    accget)   /system/bin/settings get secure enabled_accessibility_services ;;
    imevoice) /system/bin/ime set com.xgimiZ4xp.voiceime/.VoiceIME ;;
    imekey)   /system/bin/ime set com.sohu.inputmethod.sogou.tv/.SogouIME ;;
    mode0)    /system/bin/settings put secure vkime_mode 0 ;;
    mode1)    /system/bin/settings put secure vkime_mode 1 ;;
    stat)
      /system/bin/settings get secure default_input_method
      /system/bin/settings get secure vkime_mode
      ;;
    *)        $BB echo "unknown:$1" ;;
  esac
}

handle_dir() {
  for f in $1/vkreq.*; do
    [ -f "$f" ] || continue
    case "$f" in *.res) $BB rm -f "$f"; continue ;; esac
    cmd=`/system/bin/cat "$f"`
    do_cmd "$cmd" > "$f.res" 2>&1
    $BB chmod 666 "$f.res"
    $BB rm -f "$f"
  done
}

$BB rm -f $TMPDIR/vkreq.* $APPDIR/vkreq.*

while true; do
  handle_dir $APPDIR
  handle_dir $TMPDIR
  $BB sleep 1
done
