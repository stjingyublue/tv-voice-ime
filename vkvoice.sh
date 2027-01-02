#!/system/bin/sh
# 语音键切回时用：先把系统极米语音冻住并杀掉它已经弹出的语音对话页，
# 免得 voiceBin 触发的系统语音界面盖住我们的键盘
/system/bin/pm disable com.xgimi.duertts
/system/bin/am force-stop com.xgimi.duertts
echo vkvoice done
