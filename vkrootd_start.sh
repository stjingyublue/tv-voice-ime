#!/system/bin/sh
# 启动 vkrootd 守护（用 setsid 彻底脱离 adb 会话，避免 adb 断开被带走）
/system/bin/busybox setsid /system/bin/sh /data/local/tmp/vkrootd.sh < /dev/null > /dev/null 2>&1 &
exit 0
