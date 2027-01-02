#!/system/bin/sh
# 解冻系统极米语音，并确保它的服务真的在跑（pm enable 不会自动重连服务）
/system/bin/pm enable com.xgimi.duertts
i=0
while [ $i -lt 3 ]; do
  if /system/bin/ps | /system/bin/grep duertts > /dev/null 2>&1; then
    echo "duertts running"
    exit 0
  fi
  /system/bin/am startservice --user 0 -a com.xgimi.voice.SELF_SERVICE -n com.xgimi.duertts/.XgimiService
  /system/bin/sleep 2
  i=$((i+1))
done
if /system/bin/ps | /system/bin/grep duertts > /dev/null 2>&1; then
  echo "duertts running"
else
  echo "startservice failed, fallback to activity"
  /system/bin/am start -n com.xgimi.duertts/.core.adb.AdbMicActivity
  /system/bin/sleep 2
  /system/bin/am startservice --user 0 -a com.xgimi.voice.SELF_SERVICE -n com.xgimi.duertts/.XgimiService
  /system/bin/sleep 1
  /system/bin/ps | /system/bin/grep duertts
fi
echo "vksys_on done"
