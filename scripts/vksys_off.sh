#!/system/bin/sh
# 冻结系统极米语音（语音模式用）：只 pm disable，绝对不要 am force-stop
# （force-stop 会让包 stopped=true，之后 am startservice 会报 Not found）
/system/bin/pm disable com.xgimi.duertts
echo "sys_voice=`/system/bin/pm list packages -d | /system/bin/grep duertts`"
