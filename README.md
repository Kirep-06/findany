# FindAny

在别的 App 里选文件、传附件时，也能直接调出来秒搜的 Android 开源小工具。约 2.7 MB，无网络权限，默认只读。

[![Release](https://img.shields.io/github/v/release/Kirep-06/findany?label=Release)](https://github.com/Kirep-06/findany/releases/latest)
[![Android](https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?logo=android&logoColor=white)](https://github.com/Kirep-06/findany/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

> **下载安装**：前往 [最新正式版（Releases）](https://github.com/Kirep-06/findany/releases/latest) → 展开 Assets → 下载 `.apk` 安装（如 `FindAny-v0.2.0-release.apk`，支持 Android 10+；不用下 `Source code`）。

## 界面截图

<table>
  <tr>
    <td align="center">
      <img src="assets/screenshots/home-search.png" width="240" alt="首页搜索与筛选" /><br />
      <sub>打开直接秒搜、筛选与 APK 真实图标</sub>
    </td>
    <td align="center">
      <img src="assets/screenshots/system-picker-entry.png" width="240" alt="系统文件选择器里的 FindAny 入口" /><br />
      <sub>别的 App 选文件时，点左上角菜单选 FindAny</sub>
    </td>
    <td align="center">
      <img src="assets/screenshots/system-picker-findany.png" width="240" alt="在系统文件选择器里浏览和搜索" /><br />
      <sub>点顶部搜索栏秒搜并选作附件</sub>
    </td>
  </tr>
</table>

## 怎么用

1. 装好后打开点「去授权」，给一个存储权限（Android 11+ 为「所有文件访问」），等顶部变成「索引已就绪」就能用了。
2. **在别的软件里选文件**：在 QQ、FlClash、浏览器、邮箱等应用选附件时，点系统文件选择器**左上角菜单 → FindAny → 顶部搜索栏**直接搜；部分弹窗也能直接选 FindAny。
3. **自己找文件**：直接打开 FindAny 搜就行，支持图片/视频缩略图和 APK 真实图标；烦人的缓存文件夹可以去「设置 → 忽略目录」屏蔽。

## 支持的搜索写法

直接打字或点下方筛选条（类型 / 时间 / 排序）就够用，想搜得更准可以混着打：

| 写法 | 效果 |
| --- | --- |
| `合同 2026` | 空格隔开多个词 |
| `hetong` / `jsjwl` | 中文全拼或首字母（如「计算机网络」） |
| `ext:json` / `>10m` / `<500k` | 指定后缀或文件大小 |
| `周报 -缓存` | 减号排除不想要的词 |
| `/Download` | `/` 开头直接跳进对应目录 |

## 隐私与速度

- **干净安心**：代码里压根没有网络权限，关掉了系统云备份，而且默认只读（不提供删除/重命名/覆写）；每次发版附带 `SHA256SUMS.txt`。
- **搜得够快**：提前把文件名记到本地数据库里，不用每次现翻全盘。桌面 Docker 模拟 **10 万个文件** 下，第一次建库约 **3.3 秒**，平时搜一次 **0.01 ~ 0.03 秒**，切回软件自动增量更新。

---

## 更多说明（按需展开）

<details>
<summary>想搜 QQ / 微信 / 飞书等 <code>Android/data</code> 文件？（Shizuku 配置）</summary>

平时只搜下载目录、文档、照片的话**完全不用管这一项**。Android 11+ 系统把 `Android/data` 锁死了，想搜微信/QQ 等应用接收的文件，需要配合免 Root 开源工具 [Shizuku](https://shizuku.rikka.app/)（13+）：

1. 进 FindAny「设置 → 应用专属目录（Android/data）」打开开关。
2. 没装 Shizuku 的话点卡片里的「应用商店」或「官方下载」安装，Android 11+ 用系统无线调试启动（Android 10 需电脑 ADB；手机重启后需重新点一下启动）。
3. 切回 FindAny 点「请求授权」，勾选 QQ、微信、TIM、企业微信、钉钉、飞书、Telegram 等预设，或直接开「扫描全部应用目录（自动跳过缓存）」。

</details>

<details>
<summary>常见问题（搜不到 / 看不到 FindAny / 为什么只读）</summary>

- **在微信聊天框等应用里看不到 FindAny**：部分软件用的是自己写的封闭选文件页、不调用系统选择器。先在 FindAny 里搜到文件，点右侧 `⋮` →「分享」直接发过去即可。
- **刚保存的文件搜不到**：先清掉下方筛选条件、换短一点的词，确认不在「忽略目录」里，再点首页底部刷新按钮或「设置 → 立即刷新索引」。
- **能搜 PDF / Word 正文吗**：不能，只搜文件名、拼音和路径，所以才这么小这么快。
- **覆盖安装失败或拦截**：装第三方 `.apk` 按系统提示允许「安装未知应用」；如果之前装过测试版签名不一致，先卸载再装正式版。
- **为什么不能删改文件**：只读防手滑误删。需要管理时点 `⋮` →「复制路径」去系统文件管理器处理。

</details>

<details>
<summary>性能压测图表、完整数据与复测命令（25k / 100k / 300k）</summary>

以下为桌面 Docker（Linux x86-64，i7-14650HX，Temurin JDK 17，SQLite JDBC 3.49.1.0）下复用 FindAny 真实 Room 表结构、索引与查询 SQL 的合成压测结果（每种查询 100 次取 P50 / P95 / P99，手机端视机型略有浮动）：

![不同文件规模下的查询延迟对比（P95）](assets/benchmark/query-latency-p95.png)

![本地索引全量入库耗时与写入吞吐](assets/benchmark/ingest-throughput.png)

| 文件条数 | 全量入库 | `report`（P95） | `2026 合同 pdf`（P95） | `jsjwl` 首字母（P95） | `hetong` 全拼（P95） | `ext:pdf >1m -缓存`（P95） |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 25,000 | 403 ms | 5.83 ms | 19.27 ms | 18.89 ms | 8.66 ms | 8.03 ms |
| 100,000 | 3,275 ms | 7.17 ms | 31.17 ms | 23.89 ms | 9.52 ms | 26.86 ms |
| 300,000 | 17,204 ms | 8.96 ms | 36.22 ms | 29.34 ms | 12.01 ms | 76.44 ms |

- 10 万条数据中模拟 10 个目录变动（1,200 条增删改），数据库增量同步耗时 **20.26 ms**。

```powershell
# Docker 复测完整压测
.\scripts\docker-gradle.ps1 testDebugUnitTest --tests com.findany.app.benchmark.SearchBenchmarkTest '-Dfindany.benchmark=true' --rerun
# 真机 ADB 采集冷启动与内存
.\scripts\benchmark-device.ps1 -Serial 'DEVICE_SERIAL' -ScrollSeconds 30
```

</details>

---

有问题或建议直接提 [GitHub Issue](https://github.com/Kirep-06/findany/issues)，也欢迎 PR。项目由 Codex 与 Gemini 辅助开发，基于 [GPLv3](LICENSE) 开源。[![CI](https://img.shields.io/github/actions/workflow/status/Kirep-06/findany/android-ci.yml?label=CI)](https://github.com/Kirep-06/findany/actions)
