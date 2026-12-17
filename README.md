# HowMuch Beta · Android

分支 `feat/howmuch-2.0` 用于独立测试。运行 Android 10 或更新系统，桌面名称为 HowMuch Beta，包名为 `com.howmuch.app.beta`。正式版 `com.howmuch.app` 和 Beta 有独立数据、授权及签名。Beta 默认保留支付通知。两个版本同时取得通知授权时都可能记账，测试时请避免用两套提醒判断实际交易数。

## 安装和覆盖升级

在 [GitHub 预发布列表](https://github.com/erossion/HowMuch/releases) 选择版本号最新的 HowMuch Beta，下载附件中的 HowMuch-*.apk。保留旧 Beta 并直接安装，先另外导出一份加密备份。正式版独立安装。若 Android 提示签名不一致，先核对安装来源并保留数据。Actions 的 Emulator-Only 工件仅供模拟器使用。

Beta 固定证书 SHA-256 为 `3245c91a26ab9db2593c33e71f3e6e6e1fe51edb8ed6c7ce1e6c71afb3a1dfb6`。升级链从 [2.0.0-beta](https://github.com/erossion/HowMuch/releases/tag/beta-2.0.0) 开始。

## 开始试用

- 打开「流水」默认看本月。点击年月跳转，或从右上角设置更改默认范围。日历按钮切换月历，点日期看明细。
- 搜索默认查看全部历史，可切回当前范围。搜索支持空格分隔多个条件，例如 `支付宝 尾号=4321 金额=20.00`。筛选可组合账户、类型、来源、分类、标签、状态等，金额以人民币元输入。搜索历史默认关闭。手动保存的常用组合包含搜索词，仅存本机。
- 先在账户页确认自己的银行卡与尾号。付款账户不明确的来源会进入待核对。还款需要两个不同的账户。核对详情可合并来源，或确认独立入账。拆出来的来源先进入待核对。
- 导入前检查预览和余额基准，按需明确是否覆盖历史。顶部撤销仅保留最近一次受支持的账务操作，新记账会替换它。
- 统计可切换消费分析与实际资金流。账面欠款无法替代银行出具的每期应还额。
- 在设置的备份页输入密码，将加密文件保存到本机或支持回读的文件服务。保管密码和独立副本。恢复会替换整个 Beta 账本，本机保留恢复前的加密副本。CSV 是明文明细，只用于查阅。
- 「设置 → 备份与存储」可启用每日自动备份，默认关闭。可选本机或同时写入授权目录。每处保留最近 7 份，外部旧文件若已修改会保留。网盘能否同步请到文件服务确认。卸载会移除本机私有副本。请另行保管密码和外部备份。加密文件上限 32 MiB。
- 尚未验证 OriginOS 后台送达、真实支付通知组合、功耗、真机覆盖安装及云盘上传结果。请先用测试资料，保留正式版和原账单。整库加密和多设备同步尚未启用。

## 分支构建与验证

```sh
./gradlew testBetaUnitTest assembleBeta assembleBetaAndroidTest
./gradlew connectedBetaAndroidTest
```

第二条命令需全新模拟器。功能分支的测试包使用临时证书，仅用于 CI。正式发布仍由正式版本标签触发。

发布 Beta 时保管好单独的 PKCS12 及其密码。仅在受信任机器设置 `BETA_STORE_PATH` 和 `BETA_STORE_PASSWORD`，别名为 `howmuchbeta`。密钥和密码不可提交。递增 versionCode、更新版本名与测试脚本里的新旧包和已发布摘要，提交至测试分支。在干净的相同源码上运行 `./gradlew -PoptimizeBeta=true testBetaUnitTest assembleBeta`。缺少 Beta 密钥时分发构建会终止。

以 2.0.0-beta.1 为例，在 GitHub 创建指向该提交的预发布草稿，标签用 `beta-2.0.0-1`。运行 `bash tools/beta/stage.sh beta-2.0.0-1 app/build/outputs/apk/beta/app-beta.apk`。脚本将已签名的公开包、校验清单、版本信息、验证脚本和工作流推至独立的 `dist/howmuch-beta` 分支。模拟器会从上一个公开 Beta 实际覆盖安装后再附加到草稿。核对源码分支测试、签名、附件摘要与目标提交后手动公布预发布，保留原有正式 Latest。

详见[测试说明](docs/beta-verification.md)和[八份测试账单来源](docs/fixtures.md)。

---

<details>
<summary>历史资料 · v1.2.0 说明（不作为 Beta 的行为或实测依据）</summary>

# HowMuch 自动记账 App (Android)

专为个人自用打造的全自动离线优先记账 App，针对 **vivo iQOO 15 / OriginOS 7** 深度适配，覆盖 **中国工商银行、招商银行、微信支付、支付宝、云闪付及银行短信**。

## 核心特性

1. **三保险低功耗采集（方案 C）**
   - **通知监听 (`NotificationListenerService`)**：近 0 耗电事件驱动，读取工行、招行、云闪付、支付宝、微信及短信通知；先完整落库再按 App 独立开关清理冗余通知（群聊通知保护）。
   - **短信直读 (`SmsBroadcastReceiver`)**：防止 OriginOS 锁屏脱敏或长短信截断。
   - **白名单无障碍 (`PaymentAccessibilityService`)**：系统级锁死仅 `微信 / 支付宝 / 云闪付` 3 个 App（绝不触碰银行 App 界面），节流抓取支付成功页，补全零钱/花呗无通知场景。
   - **账单导入对账**：内置纯本地微信（`.xlsx`/`.csv`）与支付宝（`.csv`，自动识别 GB18030/UTF-8）账单解析与去重对账，查漏补缺。

2. **四维跨渠道智能合并与可读性账务**
   - **防误合原则**：同数据源永不互合（连续买两杯 ¥9.9 咖啡稳稳记两笔）。
   - **两阶段融合**：实时防抖合并（默认 15 秒）+ 延迟回溯补全（默认 5 分钟内不重复扣款、不二次弹通知）。
   - **微信提现手续费自动拆账**：提现 ¥1,000 到账 ¥999 自动拆分为「微信零钱提现 ¥999（内部转账）」+ 关联「微信提现手续费 ¥1（支出）」。
   - **严格区分收支**：支出（红 `-¥`）与收入（绿 `+¥`）在数据模型、分类体系、流水日汇总、统计图表、预算核算与通知规则中完全分离；每笔均生成清晰易读的系统审计 `autoNote`，绝不覆盖手写 `userNote`。
   - **余额自动校准 / 信用卡周期 / 退款自动冲销**：自动提取银行余额并记录差异日志；支持账单日/还款日与还款合并；30 天内退款自动关联原支出并在报表/预算按净支出扣除。

3. **三模式通知聚合与降噪**
   - 随时一键切换：**单笔合并** / **周期汇总（支持定时 + 满 N 笔双触发）** / **智能混合（4 个独立触发开关 + 可调支出阈值）**。
   - 通知栏自带 `改分类/备注` 轻量半屏浮窗、`标为转账`、`忽略` 快捷操作。

4. **安全隐私与扩展接口**
   - `BiometricPrompt` 原生指纹/面容解锁 + 可配置 `LockGracePeriodPolicy` 切回前台宽限期。
   - 默认方案 A 切后台隐私遮罩（前台可自由截屏）+ 独立 `FLAG_SECURE` 禁截屏开关。
   - 预留 **LLM API 分类器 (`CategoryClassifier`)** 与 **云端同步 (`SyncProvider`)** 接口。

---

## iQOO 15 / OriginOS 7 首次配置指南

1. 打开 `HowMuch → 右上角设置 → OriginOS 7 权限与保活体检`：
   - 开启 **通知使用权**、**短信权限**、**发送通知权限**。
   - 如需微信零钱/花呗付款全自动识别，开启 **无障碍服务**。
   - 点击加入 **电池优化白名单**，并在手机「i管家 → 自启动」中允许 HowMuch 自启动。
2. 在 `通知聚合与降噪设置` 中点击一键跳转 **工行 / 招行 / 云闪付通知设置**，将原 App 动账通知渠道设为“静默/无声”，把提示音交给 HowMuch 统一提醒。
3. 如开启了 OriginOS 自带「系统应用锁」，建议关闭 HowMuch 内部的生物识别锁以避免重复弹出指纹。

---

## GitHub Actions 自动构建与固定签名（强烈建议配置）

仓库已内置 [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)，推送代码或打 Tag（如 `v1.0.0`）会自动生成 Debug 与 Release APK。

为保证以后在 iQOO 15 上每次都能**直接覆盖安装新版而不丢失本地账本数据**，建议在本机生成一次固定签名密钥并添加到 GitHub 仓库的 **Settings → Secrets and variables → Actions**：

```bash
keytool -genkey -v -keystore howmuch-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias howmuch
base64 -w0 howmuch-release.jks
```

添加以下 4 个 Secrets 后即可自动用固定密钥签名发布：
- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

---

## 本地构建与测试

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew assembleRelease
```

</details>
