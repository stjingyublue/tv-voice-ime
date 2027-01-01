#!/system/bin/sh
# 早期方案（已废弃，仅作存档）：按键触发时冻住系统语音并杀掉它已弹出的对话页。
# 注意：am force-stop 会让 duertts stopped=true，后续 am startservice 会报 Not found，
# 现已改为只 pm disable（见 vksys_off.sh）。
/system/bin/pm disable com.xgimi.duertts
/system/bin/am force-stop com.xgimi.duertts
echo vkvoice done
