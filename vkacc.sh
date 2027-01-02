#!/system/bin/sh
# 确保“极米语音输入法按键”无障碍服务处于启用状态（面板方向键选取需要它）
SVC="com.xgimiZ4xp.voiceime/com.xgimiZ4xp.voiceime.PanelKeyService"
cur=`/system/bin/settings get secure enabled_accessibility_services`
case "$cur" in
  *PanelKeyService*) ;;
  *)
    if [ -z "$cur" ] || [ "$cur" = "null" ]; then
      /system/bin/settings put secure enabled_accessibility_services "$SVC"
    else
      /system/bin/settings put secure enabled_accessibility_services "$cur:$SVC"
    fi
    ;;
esac
/system/bin/settings put secure accessibility_enabled 1
echo "acc=`/system/bin/settings get secure enabled_accessibility_services`"
