# scripts

这些脚本要推到设备的 `/data/local/tmp/` 并 `chmod 755`（`VkRoot` 靠它们干活）：

```bash
adb push scripts/vkacc.sh scripts/vksys_on.sh scripts/vksys_off.sh /data/local/tmp/
adb shell chmod 755 /data/local/tmp/vkacc.sh /data/local/tmp/vksys_on.sh /data/local/tmp/vksys_off.sh
```

| 文件 | 作用 |
| --- | --- |
| `vkacc.sh` | 确保无障碍服务已启用（面板方向键需要） |
| `vksys_off.sh` | 冻结系统极米语音（只 `pm disable`） |
| `vksys_on.sh` | 解冻并拉活系统极米语音 |
| `legacy_vkvoice.sh` | 早期方案存档，已废弃（里面有 `am force-stop`，别用） |
