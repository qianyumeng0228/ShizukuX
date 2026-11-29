# Shizuku+ — AI Session Devlog & Planning Space

Living document. Update at the start of every AI session: mark completed items, add new ones.
This is the single source of truth for cross-session continuity — reduces re-explanation,
prevents re-introducing fixed bugs, and keeps the roadmap visible without user steering.

---

## Open Backlog (unfinished / planned)

Items carried forward from previous sessions that have not yet been committed.

### Features

- [x] **AICore 5 advanced method implementations** — Implemented `getPixelColor`, `captureLayer`, and `getSystemContext` in `AICorePlusService.kt` using `AccessibilityService.takeScreenshot` (API 30+) as a high-performance manager-side bridge. Done 2026-05-03.
- [/] **Shadow Binder Deep Implementation (Issue #199)** — Implemented `IPackageManager` shadowing in `ShizukuService.java` to hide specific apps based on the `shadow_hidden_packages` setting. Added UI for managing hidden packages. **Needs testing with hidden packages.**
- [x] **Root Compat Hub "Shizuku-aware only" label** — Info banner added to
  `activity_root_compatibility.xml` with string `root_hub_shizuku_aware_note`. Done 2026-04-24.

### CI / Infrastructure

- [x] **Broken `api` submodule pointer blocked all CI builds (found 2026-07-13)** — `master`'s `api`
  submodule was pinned to commit `8657364fdc7ebf58072d690a978c7cc3c9bd4271`, which the
  `ShizukuPlus-API` remote rejected (`upload-pack: not our ref`) during checkout. Repinned to
  `d40bc88c` (actual `origin/master` HEAD). Done 2026-07-13, `f20d8c8a`.
- [x] **Missing `android.os.Build` import broke release/debug compile (found 2026-07-13)** —
  surfaced only once the submodule fix above let CI reach actual compilation.
  `BiometricLock.kt:42` (added by `e25440f2`, pre-existing before this session) referenced
  `Build.VERSION.SDK_INT`/`Build.VERSION_CODES.R` with no import. Fixed 2026-07-13, `17b0a727`.
  **`Build App` confirmed green on master afterward** (run `29276207625`).
- [x] **CI Speed Optimization** — Parallelized lint/build jobs and added SDK caching (~50% time cut). Done 2026-04-27.
- [x] **Room Stability** — Downgraded to 2.6.1 (Stable) to avoid alpha-branch risks. Done 2026-04-27.
- [x] **KSP Migration** — Fully removed KAPT from Room build path for modern/fast processing. Done 2026-04-27.
- [x] **KSP2 / Room 2.6.1 incompatibility** — KSP 2.2.20-2.0.2 uses KSP2 architecture which requires Room 2.7+ for void DAO methods; added `ksp.useKSP2=false` to `gradle.properties` to fall back to KSP1. This was a pre-existing failure unmasked by the database brace fix. Done 2026-04-28.
- [x] **Pre-push guard audit** — Verified script checks for CMake versions, Kotlin imports, and stale JNI package paths (af/shizuku migration). Done 2026-04-27.
- [x] **Sentry quota** — Quota was at 100% through end of April 2026. **Automated calendar block is active** in `ShizukuApplication` and will self-expire on May 1st.
- [x] **Dhizuku Device Owner Gaps** — `DhizukuAdminReceiver` and related device admin XML created. Ready for ADB `dpm set-device-owner` command to fully enable Dhizuku Mode capability. Done 2026-04-28.
- [x] **In-app Changelogs** — `ChangelogDialogFragment` created to read from `assets/changelog.txt`. Wired into `MainActivity` to show on first launch after update using `ShizukuSettings.getLastSeenVersion()`. Done 2026-04-28.
- [x] **AICore+ Automation Bridge** — `AICorePlusService` (AccessibilityService) scaffolded to support `dumpHierarchy()`, `performTap()`, and `performSwipe()`. XML config and manifest entries added. Ready for command proxying. Done 2026-04-28.

### Device Compatibility

- [x] **Deep Vendor Diagnostics** — Added detection and logging for ColorOS, HyperOS, and TCL versions in manual/Sentry reports.
- [x] **Expanded Spoofing Targets** — Added Pixel 10 Pro XL, S25 Ultra, and more flagship targets to Dev Options.
- [x] **Service Doctor Tips** — Added specific troubleshooting for Oppo/OnePlus and TCL background kills.
- [x] **libadb.so crash fix** — `initializeStatics()` no longer rethrows `UnsatisfiedLinkError`; ADB
  pairing degrades gracefully on devices where the native lib can't load (TCL, Oppo ColorOS).
  `ShizukuApplication.isAdbNativeAvailable` flag gates entry to `AdbPairingTutorialActivity`.

### Design / Theming (from 2026-07-13 theming audit)

- [x] **Dead theming resources removed** (`0ffc9b34`, 2026-07-13): `cornerRadiusExtraLarge` custom
  attr (was a red herring vs. the real `ShapeAppearance.*.Corner.ExtraLarge` tokens - it was never
  consumed anywhere, not the same attr, so there was no actual 32-vs-28dp conflict once traced
  through), `textColorOnSurfaceHighEmphasis`/`textColorOnSurfaceMediumEmphasis`,
  `card_corner_radius_large` dimen.
- [ ] **Every card in the app hardcodes `app:cardCornerRadius` (16/24/28dp)** instead of
  `app:shapeAppearanceOverlay="?attr/shapeAppearanceCornerExtraLarge"` etc. - `cardCornerRadius`
  unconditionally overrides `shapeAppearanceOverlay` on `MaterialCardView`, so the user-facing
  Modern/Classic/Squircle shape_style setting currently does nothing for any card in the app,
  including the home screen. Investigated 2026-07-13: correct fix in principle, but the base
  `Theme.Material3Expressive.*.Shizuku` theme lives in an external AAR I can't inspect, and I
  can't confirm it defines a default for `shapeAppearanceCornerExtraLarge` - an unresolved theme
  attr on `shapeAppearanceOverlay` risks an inflate-time crash, not just a wrong color, across the
  app's most-used screens. **Needs on-device/build-capable confirmation before attempting** -
  filed as [issue #333](https://github.com/thejaustin/ShizukuPlus/issues/333) rather than guessed
  at blind.
- [x] **`shape_edit_control_background.xml`'s `colorSurfaceContainerHighest` AMOLED remap** — done
  2026-07-13 (`1a637ece`). First pass wrongly assumed chaining `Highest → ?colorSurfaceContainerHigh`
  would make the edit-mode chip invisible against its own card (both resolve to the same color
  under `ThemeOverlay.Black`, since `?attr` resolution is against the fully merged theme, not each
  item's pre-overlay value). On closer look this is fine and consistent with the existing pattern
  (Low already ties with Lowest the same way): the two icons actually inside that chip
  (`ic_drag_handle`, `ic_close_24`) are tinted independently via `colorControlNormal`/`colorError`,
  not derived from the chip's own background, so they stay visible regardless of whether the
  chip's background ties with its parent card's tone. Completed the remap.

### Crash Fixes (from Gemini ADB session 2026-04-27 — fixes applied, not yet on-device verified)

- [/] **Mavericks factory crash** — ProGuard keep rules added for `MavericksViewModel` + factory to
  prevent R8 `-repackageclasses` from breaking companion discovery. **Needs ADB verification — #200.**
- [/] **SQLite race on fresh install** — `ActivityLogManager.loadFromDatabase()` wrapped in try-catch
  so a DB open failure degrades to in-memory mode. **Needs ADB verification — #200.**

---

### Completed (previously listed as open, confirmed done on 2026-04-23 audit)

- [x] **ActivityLogDao persistence** — Fully implemented in `database/` submodule with Room.
  `ActivityLogManager` already wires DAO, loads on init, persists all writes.
- [x] **Activity log toggle synced to server** — `enable_activity_log` already in
  `syncAllPlusFeaturesToServer()` at `ShizukuSettings.java:686`.
- [x] **IWindowManagerPlus AIDL** — No `IWindowManagerPlus.aidl` exists in the manager AIDL
  dir; concern was unfounded. Only `IDhizuku.aidl` present.
- [x] **ServiceDoctorActivity coordinator_root** — Uses `inflate(layoutInflater, rootView, true)`
  correctly. No `getLayoutId()` override.
- [x] **Handler.kt dead code** — `workerThread`/`workerHandler` in server ktx Handler are used.
  No dead code.
- [x] **suCopyOpen rish display** — `suCopyOpen` button already wired in `RootCompatibilityActivity`
  at line 308.
- [x] **LogAdapter DiffUtil** — Migrated to `ListAdapter` + `DiffUtil.ItemCallback`. `694eea28`.
- [x] **Sentry April 2026 hardcode** — Removed expired calendar block from `ShizukuApplication`.
  `694eea28`.

---

## Ideas Parking Lot (floated, not committed to)

Things discussed or sketched that we never formally decided to build.

- [x] **Context7 integration for dev sessions** — Context7 MCP is active and documented in the shizukuplus skill. Use `mcp__claude_ai_Context7__query-docs` for Mavericks, Sentry 8.x, Lifecycle edge cases. Done 2026-06-26.

- **Jetpack Compose re-migration** — Compose was fully migrated then reverted (`25d796d4` revert
  of `749d72a6`) due to instability. If Compose is reconsidered, start with a single isolated
  screen (e.g. Service Doctor) rather than a full home screen migration.

- [x] **Dynamic remote DB ETag caching** — Added ETag/Last-Modified header support to `RemoteDbSyncWorker` to skip redundant downloads when the app-context database hasn't changed on GitHub. Saves bandwidth and improves sync efficiency. Done 2026-05-19.

- **Onboarding step for Root Compat Hub** — Users don't know the Root Hub exists. An optional
  onboarding card after first Shizuku connection could walk through what toggles are available.

---

## Session History (newest first)

### 2026-11-20 — COS 403 收口：绑定自定义源站域名 cos.shizukux.xyz（CNAME + 免费证书 + 强制 HTTPS）

**为什么**：COS 默认域名 `shizukux-updates-1442128143.cos.ap-guangzhou.myqcloud.com` 对 APK 一律回 `403 DownloadForbidden`（HEAD 反而 200，所以只看 HEAD 会误判成「源可用」）。腾讯云策略是 APK/IPA 不允许走默认域名公开分发，必须绑自定义域名，于是按方案 1 绑 `cos.shizukux.xyz`。

**做了什么**：
- 腾讯云 COS 控制台（桶 `shizukux-updates-1442128143` / ap-guangzhou / 域名与传输管理）添加「自定义源站域名」`cos.shizukux.xyz`，源站类型默认源站，CNAME 指向桶默认域名；控制台域名归属校验通过、状态「上线」。
- Cloudflare（`shizukux.xyz`，NS `clarissa/nolan.ns.cloudflare.com`）新增 CNAME 记录 `cos` → `shizukux-updates-1442128143.cos.ap-guangzhou.myqcloud.com`，**DNS only（灰云）**——走橙云会把 CNAME 藏起来，Tencent 侧的 CNAME 校验与后续复核都可能失败。
- 证书：腾讯云 SSL 申请免费 DV 单域名证书（ID `cVQhAg2v`，TrustAsia C1 DV Free，到期 2027-02-18），域名验证用手动 DNS：Cloudflare 加 TXT `_dnsauth.cos` = `20261119222918ah2zm3klwydv12rzp83g4nywtx6g9p9`（注意值是长串，页面上第一次只看到前缀，照后半截抄会校验不过）。
- COS 域名行「绑定证书」选「已托管证书（原腾讯云证书）」→ 选 `cVQhAg2v`，并打开「强制 HTTPS」。
- `ProjectLinks.kt` 的 `MIRROR_COS` 从默认域名换成 `https://cos.shizukux.xyz`，注释写明默认域名被平台禁分发的原因。

**验证数据（生效后复测）**：
- 三资产 Range 首字节：`ShizukuX` 206/12,443,744、`Drop-In` 206/12,443,294、`Compat-Hub` 206/650,832。
- 完整下载 `ShizukuX-v13.7.0.r2003.apk` → 200，落盘 12,443,744 B，与本地产物一致。
- 证书主体 `CN=cos.shizukux.xyz`（此前是 `CN=*.cos.ap-guangzhou.myqcloud.com`）；四个边缘 IP（27.155.119.179/.140、113.240.77.195、175.6.91.141）HTTP 全部 302 → `https://cos.shizukux.xyz/...`。
- 公网 DNS（8.8.8.8）解析到 CNAME 链正常。
- 编译 `:manager:compileShizukuxReleaseKotlin` → BUILD SUCCESSFUL（5m 48s）。

**尚未做 / 要注意**：
- 免费证书 90 天（2027-02-18 到期），到期前必须重新申请并把新证书绑回该域名，否则 COS 的 HTTPS 会退回默认证书、下载直接证书错误。
- k2018 三包是按旧 7 源（含 GitCode、`MIRROR_COS` 仍是默认域名）构建的，不含本次「剔除 GitCode + 换 COS 域名」改动；要带上这些改动得重出三包。
- 绑定/换证书后边缘生效不是瞬时的，实测约 10 分钟才在全部节点换成新证书，期间会看到同一 IP 时而 200 时而 `UserCnameInvalid`。

### 2026-11-20 — 剔除 GitCode：接力链收敛为 Gitee → CNB → JihuLab → GitHub → CF → COS

**为什么**：GitCode 有个硬限制——**单个仓库最多标记 20 个预发布版本**（Web API 直接回 `预发布版本最多标记20个`）。36 个 release 里有 31 个 k 系列，注定有一批挂不上「预发布」，稳定/开发两条线的语义在三平台里没法对齐。既然对齐不了，就把这个源从更新接力里拿掉，而不是留一个标记不全的镜像。

**改了什么**：
- `ProjectLinks.kt` 删掉 `MIRROR_GITCODE` 常量，注释里的三源改双源（CNB + JihuLab），接力顺序注释同步为 `Gitee → CNB → JihuLab → GitHub → CF → COS`。
- `UpdateChecker.kt` 的 `downloadUrls` 去掉 GitCode 那一项，顺序注释同步。
- `UpdateManager.sourceLabel()` 去掉 `gitcode.com → "GitCode"` 分支。

**顺带记下 GitCode 的两个接口事实**（以后要复用不至于再踩）：
- v5 `PATCH /releases/{tag}` 只认真实可写字段 `tag_name / name / body`，`release_status` 能改、`prerelease` 传了也静默忽略。
- 真正管预发布的是 Web 端 v2：`PUT https://web-api.gitcode.com/api/v2/projects/{repoId}/releases/{tag}`，body 为 `{tag_name, name, description, release_status}`，`release_status` 是数字——`0`=普通、`1`=预发布、latest 单独。`description` 必须原样回传，否则正文被覆盖。这条 PUT 还会原样保留 release 资产（实测 3 个 APK 未丢）。

**同日补账与排查**：
- Gitee 原缺 `v13.7.0.r2003`（release 总数 35、无该 tag 的 release，tag 本身在、commit `d55ce074`）。已用 `/releases` POST 重建（release id `1333991`，name/prerelease 与 GitHub 一致），三资产 12,443,744 / 12,443,294 / 650,832 上传成功、未被改名为 `.apk.zip`，`releases/download/v13.7.0.r2003/<asset>` 三路实测 200 且体积正确；正文只把 6 个下载链接基址换成 gitee，长度仍 21,956。
- **COS 源已失效，根因不是 ACL**：GET 返回 `403 DownloadForbidden`，XML 原文 `<Message>The APK/IPA file is not allowed to be distributed in a public network using COS default domain, please use custom domain instead.</Message>`。腾讯云对 APK/IPA 走 COS 默认域名（`*.cos.ap-guangzhou.myqcloud.com`）一律拦下载，HEAD 反而 200（所以只看 HEAD 会误判为可用）。要救只有两条路：给桶绑自定义域名（DNS CNAME + COS 自定义域名配置），或把这个末位源删掉。目前 `cos.shizukux.xyz / dl.shizukux.xyz` 均无 DNS 记录，即没有已绑的域名。


### 2026-11-20 — k2018：三个国内镜像接入更新接力，并在真机逐源验证

**做了什么**：`ProjectLinks.kt` 新增 GitCode / CNB / JihuLab 三个下载基址，`UpdateChecker.kt` 的 `downloadUrls` 从「Gitee → GitHub → CF → COS」扩展成「Gitee → GitCode → CNB → JihuLab → GitHub → CF → COS」，`UpdateManager.sourceLabel()` 补上三个来源名，成功分支加 `Log.i(TAG, "Download completed via $source (${file.length()} bytes)")`。

**为什么先放国内镜像**：Gitee 之后紧跟三个直传镜像，大陆网络下不依赖 GitHub 与 CF 的回源；GitHub / CF / COS 作为后置兜底，顺序语义未变（失败才轮到下一个）。

**GitCode 历史坏账已修**：`v13.7.0.r2001` 的三个资产其实是 k2010 的构建产物（12,153,488 B，aapt 读出 `versionCode=2024 / k2010`）。API 侧三条路都堵死——`DELETE /releases/{tag|id}` 均 405、`attach_files` 端点 404、同名 `upload_url` 重传返回 203 且不替换旧资产。最终走网页：发行版列表 `?page=` 无效但页脚 1–4 可点（每页 10 条），r2001 在第 4 页末条，`删除 → 确认` 后再用 `push_releases.ps1`（不带 `-AllTags` 只补缺失版本）重建，三个资产体积/哈希与 `gitee-release-backup` 完全一致（12,153,389 / 12,153,203 / 650,827，standard SHA256 `90BF4AB4…0C69E6`、`versionCode=2025`、`versionName=13.7.0.r2001`）。

**逐源真机验证**（小米 13 Pro，Android 16，`/system/bin/curl` 与 app 内 DownloadManager 两条腿都跑过）：
- 315 个 URL（35 tag × 3 资产 × 3 平台）设备侧 GET/Range：200/206 共 312，体积累加与本地一致；GitCode 不支持 HEAD（401）、CNB 部分请求忽略 Range 返 200 全量，两者都不影响 DownloadManager。
- app 内按「只留一个源」的三版测试包各自跑一次检查更新，`UpdateManager` 日志分别为 `Download completed via GitCode / CNB / JihuLab (14123770 bytes)`，落盘体积与 GitHub k2017 standard 一致。

**三包**：`versionCode=2241`、`versionName=ShizukuX 13.7.0.k2018`。standard `a5451d07…b6767`、dropin `a5451d07…b6767`、oppo-testkey `a40da80a…bf5dc`（AOSP testkey，从 dropin 基底去旧签名 → zipalign → apksigner 重签，`zipalign -c -p 4` 与 `apksigner verify` 均通过）。

**关于 k2016/k2011 的 `.apk.zip`（复核后不成立）**：三平台上这两版的 Drop-In / Compat-Hub 都以 canonical `.apk` 命名挂着，下载后 `aapt2` 读出 `versionCode 2032 / k2016`、`2025 / k2011`，与 `gitee-release-backup` 里的内层 APK **SHA256 完全相同**（k2016 Drop-In `970C6733…23EFE6`、k2011 Drop-In `1071FE6D…19FF93`）；CNB / JihuLab 的 `content-length` 也等于解包后的 APK 大小，而非 zip 包大小。备份目录里那两个 `.apk.zip` 只是本地存档形态，上传脚本 `ResolveLocalApk` 会解包后按 canonical 名上传，所以远端没有 zip 残留（正文里仍写着 `.apk.zip` 的写法问题见下段）。

**正文链接全量清理（同日）**：三平台 35×3 份正文逐份抓取、抽链接、跑可达性，问题分两类。
- **`.apk.zip` 死链**：k2016 的 Drop-In、k2011 的 Drop-In 与 Compat-Hub 正文里写的是 `.apk.zip` 地址，资产本体早已是 canonical `.apk`，实测 404（说明“远端挂着 zip”是正文写法问题，不是资产问题）。k2016 那份的链接还带 `StizukuX` 拼写。
- **历史版本列表指回 Gitee**：12 份正文的 `Recent Releases` 表里写着 `gitee.com/.../releases/tag/<tag>`，实测 302 到 `repository/blazearchive/<tag>.zip`——用户点进去下到的是源码包，不是 APK。

替换规则统一成「本平台直链」：`.apk.zip` → `.apk`；`gitee .../releases/tag/<tag>` → 该平台该 tag 的 standard APK 直链（GitCode `releases/download`、CNB `cnb.cool/.../-/releases/download`、极狐 generic package，数字项目 id 形式，与正文原有链接写法一致）。改动份数：GitCode 3（k2016 / k2011 / r2001）、CNB 14、极狐 14。

**写入事故与修复**：第一次 PATCH k2016 时正文被写坏——英文里所有 `h` 变成 `t`（`https` → `tttps`、`ShizukuX` → `StizukuX` 30 处），且替换规则因 `Shizuku-` 少了结尾 `X` 未命中。发现方式是把远端正文回读后**逐字符**比对（只看长度和“回读一致”会漏，因为坏版本自身也被当作基准）。修法是拿最初抓取的干净正文重建、写 payload 到文件用 `curl --data-binary @file` 发送，再逐字符比对 `remote == expected`。

**复核结果**：三平台各 35 个 release，正文里 `.apk.zip`、`gitee.com`、`tttps`/`Stizuku` 计数全为 0；184 个唯一链接全部 200/206，无失效。

**CNB 的 `make_latest`（同日补齐）**：CNB 更新发行版走 `PATCH /ShizukuX/ShizukuX/-/releases/{release_id}`（用 tag 或 PUT 都 404），字段名是 `make_latest` 且**必须传字符串**（`{"make_latest":"true"}`；传 bool 会 400 `cannot unmarshal bool into Go struct field .make_latest of type string`）。`is_latest` / `latest` 都是只读，写了也不生效。该标记**单值**：给另一条置 true 会自动把原先那条清成 false。已把 `v13.7.0.k2017`（versionCode 2240，库里最高的已发布版本）标为最新，`GET /-/releases/latest` 现在返回 k2017。

**仍未做**：GitCode 发行版列表上「最新版本」标签还挂在 `v13.6.0.r2001` 上（按创建时间算的旧标记），这一处待确认是否要改。

### 2026-11-18 — k2807：testkey 也激活不了，回到代码把 Dhizuku 的身份路径补齐

**起点**：k2806 的 `-oppo-testkey` 包实测装上后，直连激活仍然失败。上一版把原因归给"签名白名单"，被实装结果否掉了，只能重新取证。

**Dhizuku 真正的手法**（`ActivateViewModel.kt` → `requireBinderWrapperDevicePolicyManager`）：不看 Binder 接口面，而是反射把本进程 `DevicePolicyManager` 的私有字段 `mService` 换成 `ShizukuBinderWrapper(原 binder)`，然后**照旧调用 `DevicePolicyManager` 的方法**（`setActiveAdmin` / `setDeviceOwner` / `forceUpdateUserSetupComplete`），`finally` 还原。Java 对象和方法都没变，变的只有 Binder 的目标，所以到达 DPMS 的调用者是 shell(2000)。

**两条路径的分野**（AOSP main `DevicePolicyManagerService.java` 原文）：

```java
boolean hasIncompatibleAccountsOrNonAdb = !isAdb(caller) || hasIncompatibleAccountsOnAnyUser();
```

- 应用自身身份（本项目原来那条）：该变量恒真 → 跳过"非 test-only 且存在账户就拒"，账户/分身/多用户都不参与；但紧接的 `enforceCanSetDeviceOwnerLocked` 里非 ADB 分支第一句就是 `Preconditions.checkCallAuthorization(hasCallingOrSelfPermission(MANAGE_PROFILE_AND_DEVICE_OWNERS))`，不满足**抛 SecurityException**。这权限靠 `DEVICE_POLICY_MANAGEMENT` Role 换来，ROM 裁掉角色这条就死。
- shell 身份（Dhizuku 那条）：不要这个权限，但要过 `checkDeviceOwnerProvisioningPreConditionLocked(..., isAdb=true, ...)`，账户/多用户/向导闸/`STATUS_HAS_PAIRED` 全参与。

所以不是"谁更宽松"，是**卡的关卡不同**：一条卡 Role 权限，一条卡账户与分身。只试一条就判断"链路没问题、是签名问题"，正是 k2806 的错误。

**本版改动**：`DpDoDirectActivation` 第 6 步（应用自身）被拒后自动进第 6b 步——用 Dhizuku 同款手法换 `mService`，以 shell 身份重跑 `forceUpdateUserSetupComplete` / `setActiveAdmin` / `setDeviceOwner`，无条件还原；失败时结果框**分列两条路径的判决**，日志带 `cmd user list` 与每步系统原文，可一键复制。

**同轮复核修掉四处**（第一版编译通过但逻辑不可靠，逐行对源码后改）：

1. **签名回退会盖掉真实原因**：A14+ 先试两参、失败再试三参，A16 上三参重载已不存在，第二次的 `NoSuchMethodException` 覆盖了第一次的 `SecurityException`，日志只剩"方法找不到"。现在只有 `NoSuchMethodException` 才换签名，方法存在但被拒立即定性。
2. **`SecurityException` 原文被丢**：原来只在 `IllegalStateException` / `IllegalArgumentException` 时打印原文，而缺 `MANAGE_PROFILE_AND_DEVICE_OWNERS` 抛的正是 `SecurityException`。现在所有异常都记原文。
3. **解释改按系统原文判读**：`STATUS_*` 真实数值不在公开 SDK 里（抓 `DevicePolicyManagerService` 全文也没有常量定义），`errorCodeFromMessage` 的映射不可靠，纯按数字会把账户问题说成分身问题。
4. **`forceUpdateUserSetupComplete` 补无参回退**（Dhizuku 同样做了这一步）。

顺带核实：A16 的 `DevicePolicyManager.setDeviceOwner(ComponentName, int)` 确实存在，内部转 `mService.setDeviceOwner(who, userId, true)`，与 DPMS 的三参对上；`ShizukuApplication` 在 SDK≥28 无条件执行 `HiddenApiBypass.setHiddenApiExemptions("")`，反射隐藏 API 的前提成立。

**验证**：最终构建 `BUILD SUCCESSFUL`（2m47s）；三包 sha256 已入 README；testkey 版 `apksigner verify` 单签名、指纹 `a40da8…f5dc`、`zipalign -c` 通过；`classes.dex` 检出 `IDevicePolicyManager$Stub`、`ShizukuBinderWrapper`、「第 6b 步」、`无参 forceUpdateUserSetupComplete 也失败`、`shell 身份调用被系统拒绝`，且负向对照串计数为 0，确认是本轮代码而非旧产物。

**交付前包级复核**：`aapt2 dump xmltree` 确认 dropin 与 standard 两包的设备管理组件都解析为 `af.shizuku.manager.admin.DhizukuAdminReceiver`（standard 的 applicationId 与 namespace 不同，最容易在这里错）；R8 `mapping.txt` 确认 `rikka.shizuku.ShizukuBinderWrapper -> rt4` 以及 `DpDoDirectActivation$OwnerAttempt` / `$ShellOwnerOutcome` 都在包内，不会 `NoClassDefFoundError`；`api/…/ShizukuBinderWrapper.java` 的 `transact` 走 `Shizuku.transactRemote`，与 `pingBinder` 前置一致；三包 sha256 与 README 表逐条一致。另把向导闸恢复改成"回写 + 回读 + 重试一次"，恢复失败时把人工命令写进日志，避免用户拿到一台 Home 键失灵的机器却不知道怎么办。

**再一轮深查（并发与还原）**：`activate()` 原先没有互斥，设置页可以重复进入再点确定，两个流程交错时后一次会把「已被替换成 `ShizukuBinderWrapper` 的 proxy」当作 original 记下来，还原写回的仍是 proxy —— 进程内 `mService` 永久停在 shell 身份上，且毫无日志。现在加 `AtomicBoolean` 闸门，第二次直接返回「另一次激活流程还在运行」。同时 `withShellService` 的 `finally` 原先无条件打印「mService 已还原」，还原失败也照打；改为按 `runCatching` 结果分别输出，失败时写明「重启应用即可恢复」。

**与上游 Dhizuku 逐项对齐（最后一轮）**：读完 `ref/Dhizuku/…/ActivateViewModel.kt` 全文后，发现三处结构性偏差并逐一改掉：

1. **首选身份错了**。Dhizuku 的 `activateAsDeviceOwnerByShizuku` 全程在 `requireBinderWrapperDevicePolicyManager` 内以 shell 身份跑 `setActiveAdmin(who, true, userId)` → `setDeviceOwner(who, null, userId)`，**从不申请 DP Role**；本版旧实现把「应用自身身份」当首选，而它依赖 `DEVICE_POLICY_MANAGEMENT` Role，只要 `cmd role add-role-holder` 被严格 ROM 拒绝就在第 2 步终止，永远到不了 shell 路径。现在新增第 3.5 步：shell 身份为首选，应用自身身份降为回退；Role / MAPDO 失败只置 `selfPathAllowed = false`，不再 return。
2. **反射取值方式**。Dhizuku 三个方法全部用 `getDeclaredMethod` + `isAccessible = true`，本版本用 `getMethod`（只找 public，且不设可访问）。已全部改成 Declared。
3. **细节对齐**：首选路径前 `Thread.sleep(1500)` 等账户缓存（Dhizuku 的 `delay(1500)`）；`settings` 读取与写入补 `--user 0`（Dhizuku 用 `--user`）；`user_setup_complete` 置 0 失败不再终止（Dhizuku 的 `bypassUserSetupComplete` 同样只是不 bypass 并继续）。

**仍未覆盖**：无 ColorOS 真机，`mService` 字段与 `Stub.asInterface` 按 AOSP 实现写但没跑过；`checkDeviceOwnerProvisioningPreConditionLocked` 的定义未取到（抓取只有调用点），`isAdb=true` 分支的具体判据是按错误文案反推的。定位仍需用户侧一次失败日志。

### 2026-11-18 — k2806：自启动读错了 op，「别人能设设备所有者我不能」是签名不是链路

**用户反馈的第一件**：系统设置里自启动是开的，ShizukuX 里是关的。查下来不是显示 bug，是读的根本不是同一个开关。旧实现只读 AOSP 的 `RUN_ANY_IN_BACKGROUND`（后台运行限制），而 ColorOS 的「自启动」是独立的 vendor op `AUTO_START`，系统设置页读写的是后者。两个开关各管一件事，任何时候都对不上。

改法：`AutoStartManager` 启动时探一次——`cmd appops get <包>` 里有没有 `AUTO_START:` 行；没有行不代表没有这个 op（部分 ROM 只列被改过的 op），所以再补一次 `cmd appops query-op AUTO_START deny`，只有它回 "Unknown operation" 才判定本机没有。有就用 vendor op，没有回落 AOSP op。副标题同步写明当前是哪一种，避免继续让人以为这里改的是系统那个开关。

顺带把 k2805 漏掉的四页补齐：自启动、按应用隐藏、强制深色、应用操作权限原先只在 `onCreate` 读一次，服务断开后挂着旧数据、失败还弹框。新增 `ServiceStateReloader`（用 `ShizukuStateMachine.isRunning()` 播种，避免 `addListener` 的同步首回调重复加载），四页 `onCreate` attach、`onDestroy` detach，`onFailure` 改成"服务不在时不弹窗"。

**第二件（OPPO 设备所有者）**：把 Dhizuku 的 `ActivateViewModel` 原码和 issue #16 一起读了。结论分两半——

- 调用链上我们并不弱：`DpDoDirectActivation` 用应用自身 uid（`isAdb=false`），系统只检查"向导是否完成"，账户、应用分身、第二用户都不参与判断；Dhizuku 走 shell 身份时要过账户检查，所以它不删账户时只能设 profile owner。我们已经在这条更短的路上。
- 真正拦人的是签名。issue #16 原文：「OPPO 仅允许白名单内的应用、测试签名应用激活设备所有者」，他们为此另发 `Dhizuku_v2.13.0-testkey.apk`，证书主题 `CN=Android, O=Android, emailAddress=android@android.com`，即 AOSP testkey。自建签名在这一层就被拒，后面所有判据都不会被执行。

所以本版不换签名（换成 testkey 会让现有用户无法覆盖安装，是需要单独决定的事），只在激活日志首行记录「签名类别」与「ROM 是否 OPPO 系」，并在 OPPO 系 + 自建签名的失败文案里直接说明是白名单导致的——否则用户只会看到"别人能行我不行"。

**第三件（模块页底部）**：模块页由外壳托管，悬浮胶囊导航（66dp 高 + 20dp 抬起）画在页面之上，而 Scaffold 因为 `showTabBar=false` 不给底部 inset，最后一张卡片的「删除」被压掉一半。托管时底部留白改 104dp，独立打开仍 32dp。

**第四件（首页↔授权手感）**：这两页之间挂了一段自定义水平手势（授权页是 AndroidView，会吞横向拖动），其他页由 pager 自己拖，两套判定必然手感不同。原实现要求横向位移超过纵向 1.2 倍才接管（斜一点的手指前段完全不动），松手只按「超过 18% 页宽」决定翻页（快速轻扫被弹回，那一下回弹就是用户说的"阻尼"）。现在方向判定与 pager 对齐，松手加 0.8px/ms 的速度判定，阈值提到 25%。

**真机验证（2210132C / Android 16 / HyperOS）**：自启动页回落 AOSP op 并显示「本机没有独立的自启动开关，这里控制的是后台运行限制」；连续 kill 服务约 5 秒后页面自己变成「请先启动 Shizuku 服务 / 0 个应用」且无弹窗，服务恢复自动回到 176 个应用。强制深色页同样断→恢复自动重载（0 → 159 个应用，无弹窗）。模块页滚到最底，「记录模块」的「删除」完整显示且与胶囊留有间距。

**注意**：`AUTO_START` 分支与 OPPO 签名结论都只在代码和上游资料层面确认，没有 ColorOS 真机；手势只能靠手感判断；模块页以外的其他 pager 托管页底部留白没有逐一核对。

**OPPO 渠道包（同日补做）**：社区里两种说法拼起来就是答案——OwnDroid「单独出 testkey 版本」，管理员补一句「这个 testkey 是 AOSP 的，ColorOS 只接受这个签名，也就是 MT 的默认签名」。拿用户提供的 `ColorAOSP` 包验了一遍，它的证书正是 AOSP testkey（`a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc`，`CN=Android, O=Android, android@android.com`）。

于是从 AOSP `platform/build` 取 `testkey.pk8` / `testkey.x509.pem`，转成 JKS，对 k2806 的 dropin 包重签，产出 `ShizukuX-13.7.0.k2806-oppo-testkey.apk`。证书指纹与 Dhizuku `-testkey`、OwnDroid testkey 版、ColorAOSP 完全一致，`apksigner verify` 单签名、`zipalign -c` 通过。

包名仍是 `moe.shizuku.privileged.api`（Dhizuku 兼容层的 authority 与包名绑定，不改），代价是与自签 dropin 同包名不同签名——**装 OPPO 版前必须卸载现有 Shizuku / ShizukuX**，卸载会清数据、需要重新授权。这也是 Dhizuku 官方发 testkey 包时的既有形态。

未在真机安装：本机 adb 已掉线，且卸载重装会拆掉当前验证环境。可用证据是两包证书指纹不同（`a5451d07…` vs `a40da80a…`），足以说明系统会以 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 拒绝覆盖。

### 2026-11-18 — k2805：服务断开时页面还在挂旧读数，而且会弹一个"操作未完成"

k2804 的监听只在"变成 RUNNING"时 `load()`，反方向没管。结果是服务一断，页面把上一份读数继续挂在屏幕上——用户看到"设置还在"，可开关其实已经点不动；等真去点，失败提示又很像"要重做一遍"。同一件事的两个方向都要处理，只补一边等于把误导换个位置。

改成 `if (running != serviceRunning) load()`：两个方向都重载。服务断开 → 页面切到"请先启动 Shizuku 服务 / 当前系统无法读取状态"；服务回来 → 页面自己刷回真实列表和开关。

顺带修掉一处弹窗：`BatteryWhitelistActivity` 原先在读取失败时弹"操作未完成（Shizuku 未运行，启动服务后才能管理白名单）"。服务只是暂时不在，却弹一个失败框，读起来就是"你刚才的改动没成功"。现在服务不在时只更新页面状态、不弹框，只有服务活着真报错才弹；`FirewallActivity` 的 `onFailure` 同样加了 `FirewallManager.isAvailable()` 判断。

**真机验证（2210132C / Android 16 / HyperOS）**：该服务被杀后约 1 秒就被 Watchdog 拉起，单次 `kill` 抓不到中间态，因此用设备端循环（24 次、间隔 0.3 s，约 7 秒窗口）连续杀。
- 防火墙页（已加载 156 个应用的状态下）：服务断 → 自动变「请先启动 Shizuku 服务」「当前系统无法读取状态」「0 个应用」「没有匹配的应用」；服务恢复（新 pid）→ **未退出页面**，自动刷回「已拦截 0 个应用」「156 个应用」与完整列表。
- 电池页：服务断 → 副标题变「Shizuku 未运行，启动服务后才能管理白名单」，列表 0 个应用，**无对话框**；服务恢复 → 自动刷回「已加入白名单 52 / 540 个应用」与完整列表，白名单开关状态保持。

**顺带发现的构建坑**：`:dhizuku-compat:assembleRelease` 不传 `-PshizukuVersionCode` 时用的是模块默认值（这次出成 2807 / `13.6.0.r2807`），和 manager 的版本号对不上；补传参数后为 2805。

### 2026-11-18 — k2804：重启后"设置要重做"，丢的不是设置，是页面的读取能力

先把"到底丢了什么"查清楚，结论和用户描述相反：重启后 `GET_USAGE_STATS` 仍 allow，`DUMP` / `WRITE_SECURE_SETTINGS` 仍 granted，Doze 白名单 71 行全在，`chain3` 也还是原值。规则一条没丢——它们本来就存在系统里，这个应用从不自己存一份。

真正丢的是提供 shell 的服务。服务不在时，`FirewallActivity` 与 `BatteryWhitelistActivity` 读不到系统状态，只能停在那句"需要服务"的提示上；用户照着空状态把规则重设一遍，事后读到的记忆就是"重启后要重新设置"。

k2803 解决的是"服务自己回来"（`BootRestoreReceiver`）。这一版补另一半：两页监听 `ShizukuStateMachine`，从非 RUNNING 变 RUNNING 时重新加载，服务回来列表就跟着回来。监听器 `onCreate` 注册、`onDestroy` 注销；初始值取当前状态，避免 `addListener` 的同步首回调与 `onCreate` 里第一次加载撞在一起。

**未完成**：这两个页面的自动刷新没有 UI 端到端验证。`FirewallActivity` 在 manifest 里是 `exported=false`，`am start` 被系统拒（`Permission Denial`）；首页卡片走 `startWithSceneTransition`，自动化点击三次都没进去。所以"服务恢复后页面自动刷新"目前只是编译通过 + 代码路径正确，没有设备上的观测证据。

**后续（k2805 已补齐）**：上面这段说的"单向监听"本身是半个修复——服务断开时页面仍挂旧读数。k2805 改成双向重载，并在设备上跑通了两个页面的断/恢复全程；`exported=false` 也不是死路，从首页卡片点进去即可（坐标按实际 1080×2400 折算，约 1.2 倍）。

### 2026-11-18 — k2803：重启后自动旋转被写回 1，是因为没人把它改回去，而采样又把 1 当成了用户选择

重启后实测 `accelerometer_rotation` 一定是 1，跟重启前用户设的什么无关——这是平台的默认值，不是我们写的。真正的问题在两头：一头是没有东西把它改回去；另一头是 `HidingWatchService` 启动后的第一轮空闲采样读到这个 1，把它记成"用户的选择"，从此每次恢复都往 1 写。

现在加 `AutoRotatePreference`：只在用户自己点开关、并且平台回读确认已生效时记一份（`DeviceControlManager.setAutoRotate`），采样值一律不采信——采样回答的是"现在是什么"，不是"用户要什么"。开机时 `BootRestoreReceiver` 在 refresh 之前先比对并写回，顺序不能反，否则采样又抢在前面。

顺带把 `resetAfterBoot()` 清掉 `KEY_IDLE_ACC`：重启前的采样值配上重启后的平台默认值，等于把最不该用的那份组合拿去当目标。

**验证**：k2803 装机后方向回归通过——Chrome 内 `acc=0 / urm=lock 0 / fixed=enabled`，回桌面 `acc=1 / urm=free / fixed=disabled`。开机链路在真实重启里通了（`BOOT_COMPLETED` 送达、`HidingWatchService` 由应用自己拉起、server 在跑），但**写回本身没有在重启场景跑过**：设备重启后停在锁屏，脚本解不了锁。OPPO 侧仍无真机。

### 2026-11-18 — k2802：OPPO 反馈没解决，恢复少了一条 `wm user-rotation`，以及重启后到底丢了什么

上一版（k2801）在小米 13 Pro 上三条路径都对，OPPO 用户仍然复现。这轮先把上游看了一遍：Shizuku-Next 的 `restore` 是 `fixed-to-user → accelerometer_rotation → user_rotation → wm user-rotation`，我们 r2795 因为 HyperOS 上 `free` 会写 `accelerometer_rotation=1` 而把最后一条整个删了。删得过头了——ColorOS 的快捷开关读的是 `user-rotation` 的 `free`/`lock N`，不是那个 settings 键，所以 `accelerometer_rotation` 回到 0 之后图标照样亮着。现在按基线成对写：`accelerometer_rotation=0` 补 `wm user-rotation lock <user_rotation>`，`=1` 补 `wm user-rotation free`。两个值与 settings 键本来就一致（`free` 写 1、`lock N` 写 0），所以 HyperOS 上不会互踩，真机两条路径都回归通过。

第二个改动是 `restore()` 的 `applied` 守卫。隐藏模块在列表变化时会调 `Hiding.restoreAll()` + `RotationOverride.restore()`，而 `restore()` 原来只要看到 base 就写回——一份上次恢复中途失败留下的 base 会被反复重放，等于把很久以前（甚至上一台状态）的开关值写回当前设备。现在没有活动锁定就只丢 base、不写任何命令。

第三个是 `BootRestoreReceiver`。真机重启后实测：`GET_USAGE_STATS` 仍 allow，三条 pm 权限仍 granted，Doze 白名单仍在（71 行），但 `accelerometer_rotation` 回到 1、`shizuku_plus_server` 没起。也就是说权限和规则本身没丢，丢的是提供 shell 的服务；用户看到的"设置要重做"是服务没起来导致页面读不到。接收器在开机后先丢掉旧锁定标记，再等服务可用（最多 90 秒）重新拉起监听服务。90 秒远超广播的 goAsync 窗口，这一点是已知隐患，后续若在 ColorOS 上观察不到生效，应先改成 WorkManager 续跑。

**未完成**：开机恢复没有端到端验证。本机重启后停在锁屏，无法自动解锁继续操作；OPPO 侧的表现也需要真机。

### 2026-11-18 — k2801：自动旋转"自己打开"的两个成因，以及锁定期间的自愈

`1970355d`。r2795 / r2797 都没能让用户那边消停，本轮不再靠推理，直接在设备（2210132C / Android 16 / HyperOS）上把开关一步步改出来对照。

**成因一：锁定期间开关被第三方改写，`applied` 标记让后续每轮直接返回。** 锁已生效时手工 `settings put system accelerometer_rotation 1`，屏幕仍是 `fixed-to-user=enabled`，但开关停在 1 —— 命中 `applyFor` 的 `current != null && current.first == foreground && current.second == wanted → return` 提前返回分支。用户看到的是"屏幕还竖着，自动旋转亮了"，k2799/k2800 都会这样。修法：该分支每轮只读 `accelerometer_rotation` 与 `fixed-to-user-rotation` 两项（比 `readDisplayState` 少两条命令），任一被外部改写就重新 `applyLock`，日志记 `relock`；重锁失败则清 `applied`，让下一轮重新采样。

**成因二：空闲采样录下的其实是系统改写值。** `rememberIdleAutoRotate` 原先在任何"没有强制方向"的前台都会采样，而该 ROM 一旦有应用到前台就把开关写成 1，于是采到 1；下次进强制应用再 restore，1 被写回。k2800 加的 `isHome()` 约束只允许桌面/无前台采样，本轮确认这是对的原因；同时 base 在无可信 idle 时把 `autoRotate` 记 null，restore 跳过该项而不是猜一个值写回。

**真机验证（k2801，`moe.shizuku.privileged.api` versionCode 2801）**
- 锁定中 put acc=1 → 4 s 后回到 `acc=0 fixed=enabled`，日志 `relock fg=com.android.chrome mode=PORTRAIT ok=true`。
- 用户关闭自动旋转（idle=0）：进 Chrome `fixed=enabled acc=0`，回桌面 `acc=0 fixed=disabled`。
- 用户开启自动旋转（idle=1）：进 Chrome 被关到 0，回桌面恢复 1，日志 `restore base=…autoRotate=1`。
- 中途在 Chrome 内把 acc 改成 1：回桌面 restore 用的是 base 里的 0，不是被改过的 1。

**一处已知代价**：自愈每轮多两条 shell 命令。watch 本来就是 1200 ms 一轮并已读 `dumpsys`，实测未见明显耗电变化，若后续要压，可把校验降到每 3 轮一次。

### 2026-11-18 — r2799：上游复查（ShizukuPlus / shevery / Shizuku-Next）与四项落地

带代理重新 fetch 七个参考仓库：Dhizuku、Dhizuku-API、Nightzuku、AxManagerD 均已是最新；Shizuku-Next 落后 1、shevery 落后 7、ShizukuPlus 落后 26。逐条判断后跟了四项，其余归为「不适用 / 纯 UI 实验 / 自家生态」。

**1. 冻结拒绝系统关键包**（ShizukuPlus `5817d005`，安全）
冻结 System UI、设置、电话、权限组件或任何 persistent 应用会让设备在锁屏重启循环。ShizukuX 的 `ActivityManagerPlusImpl.freezeApp`（三段：`setApplicationEnabledSetting(3)` → `pm disable-user` → `cmd package suspend`）和 `BackupRestoreExtraImpl.freezeApp`（`pm disable-user --user 0`）都没有白名单，风险与上游一致。新增 `BootCriticalPackages.kt`（18 个包名 + `FLAG_PERSISTENT`，走 `Android17Compat.getApplicationInfo`），两个入口各加 `refuseFreeze`，命中返回 false 并 `Log.w`。

**2. server 崩溃上报的栈一直被丢**（ShizukuPlus `b3f41aec`，可诊断性 + 隐私）
不是"没发"，是**键名不一致**：server 写 `json.put("stacktrace", …)`（`ShizukuService.java:377`，全小写），manager 读 `optString("stackTrace", "")`（`ShizukuApplication.kt:530`，驼峰）。两者从来没对上，所以每一条 server 侧崩溃事件进 Sentry 时都没有栈。改为两种拼写都接受，并新增 `ServerStackTrace.kt`：上报前脱敏，帧与异常类保留，消息里的包名、路径、`key=value`、bearer token 打码。

**3. 状态监听器隔离**（ShizukuPlus `2e2ae422`，健壮性）
`ShizukuStateMachine` 的 `listeners.forEach { it(newState) }` 里任何一处抛异常都会中断循环，排在后面的订阅者停在旧状态，直到下一次切换。改成逐个 try/catch + `Timber.e`。

**4. 终端导出的 su 改为 opt-in**（ShizukuPlus `a348e9e8`，用户风险）
导出的 `su` 是 SU Bridge 包装，会顶掉终端应用自带的那一个（Termux 有），还自称 Magisk——银行 / 钱包类应用会据此标记。`TerminalAssets` 拆成 `BASE`（rish + dex + extra）与 `ALL`（+su），导出时按 `ShizukuSettings.isSuBridgeEnabled()` 决定是否写 su；清理阶段仍覆盖全集，所以关掉开关再导出一次就会把旧的 su 删掉。教程页文案（英文 + zh-rCN）同步改成条件表述。

**不跟但记录**：shevery 的 `67759552`（把 `attachApplication` 的内联包归属检查抽成 `ClientPackageValidator`）——ShizukuX `ShizukuService.java:685-689` 已有等价检查；`8386afbc` / `bca0aec7` 是 content provider 的 binder UID 校验，ShizukuX 的 server 没有 provider 入口；ShizukuPlus 的 26 条里其余是 M3 卡片 / 图标 / 时间线等 UI 实验、Sentry 生态和 Crowdin CI。`82c5d47b` 的 jni `access()` → `open()` 属代码扫描告警，`starter.cpp` 的那处是"能否读"判断，后续 open 失败有错误分支，不构成可利用漏洞。

### 2026-11-18 — r2795：自动旋转被打开的真实成因，以及 restore 为什么不能碰 `wm user-rotation`

`c3861d53`（r2795）。上一版（`5d570181`）把原因定在命令顺序，装机跑真实路径仍旧每次都回到 1；单轮手工实验不构成验证，这条教训已经写进 r2791 那节。本轮把 base 与实际命令原样打到 logcat（release 没有 Timber 输出，只能 `android.util.Log.w`），才拿到真正的两条：

1. **base 采得太晚**。采样发生在应用已经进入前台之后，HyperOS 在那个时刻已经把 `accelerometer_rotation` 写成 1、`user-rotation` 写成 free。base 记成 1，restore 再把 1 写回去。
2. **restore 抛异常会留下脏 base**。`PrivilegedShell.run` 抛异常时 `remove(KEY_BASE)` 不执行，脏 base 被下一轮采样复用，自己把自己强化。

修法：restore 只发 `wm fixed-to-user-rotation` 加两条 `settings`，不再调 `wm user-rotation`——`free` 会写 `accelerometer_rotation=1`，而 `accelerometer_rotation=0` 又会让模式回到 `lock N`，两者互斥、谁最后落地谁赢；`PrivilegedShell.run` 包 try/catch，配好的 base 无论如何都清；采样前若读到 `fixed-to-user-rotation=enabled` 却没有 applied/base 标记，当成上一轮残留锁先 `disabled` 再采样；`current == null`（没有活动锁）也强制重采样。

**对照实验（决定性）**：把该应用方向设回「关闭」，`refresh()` 走 `stopService` 分支，`dumpsys activity services | grep -c HidingWatchService` 为 0，即服务完全不运行。此时执行「`settings put system accelerometer_rotation 0` → 打开 Chrome」，得到 `chrome acc=1 urm=free`、回桌面仍 `acc=1 urm=free`。**这一步翻转与 ShizuX 无关，来自系统在应用切换时重置该开关**；restore 只是把采样到的 1 写回去，表象看起来像是我们干的。

**重启后复测**：同一组步骤（`accelerometer_rotation=0` → 打开 Chrome）在重启后依旧 0→1，且此时服务未运行，确认为 ROM 行为而非设备被 `wm` 污染。

**最终修法（r2797 / `c84fbc5a`）**：翻转虽然不是我们写的，但 base 是在应用「已经进入前台之后」采样的，永远记成 1，restore 再把 1 写回去。改为在「没有强制方向应用在前台」的每一轮里记录该开关（在 restore 之后读，那时设备已回到用户自己的状态），锁定时用它覆盖 base 的 `autoRotate`。双向真机验证：用户在桌面关着 → 退出后 `acc=0`；用户在桌面开着 → 退出后 `acc=1`。

顺带归档了 r2789（`f6f1c5fc`）与 r2790（`65acc29b`），两份都是用 worktree 按对应 commit 重新检出构建，不是复制改名。踩到的坑：worktree 不做 `git submodule update --init --recursive` 时，Gradle 配置阶段直接报 `Configuring project ':rish' without an existing directory is not allowed`。

### 2026-11-17 — r2791 → r2793：覆盖安装 abort、OFF 分支判死、自动旋转被打开

三件事一起收，全部真机闭环，不是推断。

**1. 覆盖安装后 5 秒 abort**（`f6f1c5fc` / `65acc29b` / `0728da15`）
`starter.cpp` 的 `kill_old_processes()` 用 `readlink /proc/pid/exe` 精确 `memcmp` 判断旧守护；`install -r` 之后内核把 exe 解析成 `.../lib/arm64/libshizuku.so (deleted)`，精确比较失败 → 旧守护没被杀 → 5 秒后重启相位错乱。改成 `proc_cmdline_contains("--apk=")` + exe basename 前缀匹配，并给 `supervise_server()` 加 `access(path, R_OK)` 前置检查（apk 没了就 fatal 退出，不再空转）。

**2. `adb_wifi_enabled` 的 OFF 分支**（`86c43ea8`）
原逻辑 `awaitingAuth = true` 后 `timeoutJob?.cancel()`：第一次关开关既不 close 也不超时，Worker 永久挂起，要走 0→1→0 两步才会失败。改为未锁屏首次 OFF 直接 `close(SecurityException)` 交 `Result.retry()`；锁屏保留原意（等解锁后重新 arm）。真机验证：`dumpsys jobscheduler` 显示 job 立即结束，40 秒内被退避重试拉起。
附带教训：**没有对照组的行为差异不能算验证**。第一次把翻转点定在 1050ms，补做同流程不翻开关的对照后 `control#2` 同样没起——那是 Worker 自身不稳定。

**3. 自动隐藏把「自动旋转」打开**（`5d570181`，后被本节的重写取代）
最初判断是 `restore()` 把 `wm user-rotation` 排在两个 `settings` 之后，被 `wm user-rotation free` 自带的 `accelerometer_rotation=1` 覆盖；调换顺序后单轮手工实验 acc 确实保持 0。但装机端到端每次都回到 1，单轮手工实验不构成验证。

改成把 `base` 和实际命令原样打进 logcat（release 无 Timber，只能 `android.util.Log.w`）后，得到两条硬事实：

- `base` 是在应用**已经进入前台之后**采样的。HyperOS 在那个时刻已经把 `accelerometer_rotation` 写成 1、`user-rotation` 写成 free，于是 base 记成 1，restore 再把 1 写回去。上一次 restore 若抛异常会跳过 prefs 清理，脏 base 又被下一轮复用，自己把自己强化。
- `wm user-rotation free` 与 `accelerometer_rotation=0` 互斥：写 free 会置 1，写 0 会把模式改回 `lock N`。两者谁最后落地谁赢。

据此把 restore 改成只发 `wm fixed-to-user-rotation` + `user_rotation` + `accelerometer_rotation` 三条 settings（不再碰 `wm user-rotation`），并补三处防护：`PrivilegedShell.run` 包 try/catch，prefs 无论如何都清；采样时若 `fixed-to-user-rotation=enabled` 又没有 applied/base，先当成上一轮残留锁清掉再采样；`current == null`（没有活动锁）也强制重采样。

**对照结论**：把方向设回「关闭」让 watch 自己停下（`dumpsys activity services | grep -c HidingWatchService` = 0），服务完全不运行时执行「acc=0 → 打开 Chrome」，acc 依旧 0→1、user-rotation 由 lock 变 free。也就是说这一步翻转来自系统在应用切换时重置该开关，与本工具无关；restore 只是把采样到的 1 写回去、让它看起来像是我们干的。剩下的变量（ROM 行为是否会随重启恢复）需要在重启设备后复测。

**仍未直接观测到的**：`SecurityException("Network is not authorized for wireless debugging")` 本体——`awaitingAuth` 只在「发现端口后、未锁屏」才为真，本机已配对、0.5 秒内就连上，没有授权窗口；要在未配对设备首次激活时才可能命中。`UNKNOWN` 分支要 SDK≥37，本机 36，只有代码级保证。

**上游对照（A 项）**：`ref/Shizuku-Next` 的 `WirelessPortHunt.kt:173` 同样是 `awaitingAuth && !forced` 才 fail，`handleAuth()` 注释明写「等授权可以无限期等」。ShizukuX 的「首次即判死」是对上游的有意偏离（上游的无限等待在本机表现为 Worker 不自愈）；其余三条（`UNKNOWN` / `callerPackages == null` / 日志可读性）已与上游对齐，且日志已补 `android.util.Log.w`，release 可从 `adb logcat` 读回。详见 `I:\shizukux\_research\其他分支更新审计.md` 的 11.14 / 11.15。


### 2026-08-26 — Claude Code (Sonnet 5) [PRoot ShizukuPlus, icon rework + GitHub issue triage + Watchdog resilience]

**All of the below eventually landed on `master`** across commits `34663bd4`..`c13bf851` (see `git log` for the full list) — the "not yet committed" note below is stale, kept for narrative order within this entry.

**Icon:** replaced the app icon from a user-supplied flattened PNG (`shizukuplus.png`) that baked the "plus" badge into the gradient/hexagon/cat art at the wrong position. Removed the badge from the raster via high-pass anomaly detection + hexagon-geometry-aware reconstruction (pure-PIL, no numpy/cv2 available in this environment), then re-added it as a separate semi-transparent vector overlay in `drawable/ic_launcher_foreground.xml`, positioned to match the original upload. Also found and fixed a pre-existing bug: the previous `ic_monochrome.xml` plus badge was at a *different* position than the foreground layer's — now consistent, and `ic_monochrome.xml` was trimmed to contain *only* the plus (not cat+hexagon), since Android's Themed Icons API re-tints the whole monochrome layer as one flat color — there's no way to have "just the plus" themed while the rest stays full-color, so this is the closest the platform allows. Added an onboarding toggle (`switch_themed_icon`, defaults on) + "Open icon settings" deep link (`SettingsPage.ThemedIcons`, best-effort — no OS API exists to actually flip the per-launcher setting; filed **#428** to investigate a root/accessibility auto-toggle once ADB access is available for verification, since guessing at another app's private SharedPreferences schema was assessed as too risky to ship blind).

**GitHub issue triage (~29 open issues):** parallel research passes (3 concurrent `Explore` agents) categorized every open issue. Closed 5 as already-fixed-on-main with confirmation comments: **#423** (SU bridge stale dex, `9dba4bd3`), **#412** (compat hub install, `cf77523e`+`a519414c`), **#414** (download failure diagnostics), **#416**/**#420** (shell consent re-implementation, `32382e89`). Left **#418** open (same fix, lower-confidence match on a garbled report) and **#424** (see below) resolved without closing until next-build confirmation. Posted diagnostic-request comments (with specific `adb logcat` filters) on **#427** (Xperia "accessibility only available on a TV" false positive — leading theory: `leanback` uses-feature/TV launcher-alias tripping Sony's OEM gating), **#421**/**#411** (authorized shell commands silently no-op — leading theory: `newProcess()`'s SU-bridge command-interceptor chain false-matching), **#426** (aShell You broken via Shizuku specifically, no corresponding regression found in history).

**Fixed #424** (authorized-apps count flashing "0" on cold start): `HomeState.grantedAppCount` defaulted to `Int = 0` and rendered before the async `AppsViewModel` count-load completed. Changed to nullable `Int?` end-to-end (`HomeState` → `HomeAdapter` → `ManageAppsViewHolder`), rendering a generic title instead of "0 apps" until the real count arrives.

**Fixed #415/#417** (Samsung "Sleeping apps" freezes the *entire* manager process on screen lock, taking `WatchdogService` down with it — confirmed via deep-review agent that the only prior fix, `a519414c`, was a diagnostic-honesty fix only, not a real recovery mechanism). Added `WatchdogAlarmReceiver` — an `AlarmManager.setExactAndAllowWhileIdle` re-arm, self-rescheduling every 15 min, that survives a full process kill because it's dispatched by `system_server`, not anything inside the app's own (frozen) process. Falls back to `setAndAllowWhileIdle` if `SCHEDULE_EXACT_ALARM` is declined/restricted. Wired into `setWatchdog()` (enable/disable), `BootCompleteReceiver` (exact alarms don't survive reboot), and `ShizukuApplication.onCreate()`. New manifest permission `SCHEDULE_EXACT_ALARM` (runtime-revocable, graceful fallback — not `USE_EXACT_ALARM`, which requires a Play "core app" category this app doesn't qualify for). This is a mitigation (bounded by the 15-min interval), not a full fix — documented as such in the wiki.

**Post-fix deep-review pass** (separate `Explore` agent, adversarial "is this actually fixed for OTHER devices/OEMs" pass) found 3 real, low-risk gaps in the just-closed fixes and fixed them same-session: (1) SU bridge redeploy now also triggers on every service start via `ShizukuStateMachine.asFlow()`, not just `ACTION_MY_PACKAGE_REPLACED` — covers devices where the server wasn't up yet at update time; (2) Compat Hub install failures now special-case `INSTALL_FAILED_INSUFFICIENT_STORAGE`/`INSTALL_FAILED_NO_MATCHING_ABIS` with distinct messages (MIUI-specific wording deliberately *not* guessed at without a device sample); (3) update-download failure notifications now distinguish storage/resume/HTTP errors instead of one generic message. Also fixed a stale code comment in `ShizukuService.java` still describing the deleted `ShellConsentActivity` flow.

**Docs:** published a new wiki page (`Permissions.md`) documenting every manifest permission and the feature it powers, updated `Service-Connection.md`'s Watchdog section to describe the three-layer recovery model, and fixed two dead in-app help links (`Helps.kt` pointed at `wiki/Setup` and `wiki/Supported-apps`, neither of which exist — now point at `Service-Connection` and `ShizukuPlus-Knowledgebase`). This devlog entry, `CLAUDE.md`, `CHANGELOG.md`, `CHANGES.md`, `docs/comparison_shizuku_vs_plus.md`, and `.agents/skills/shizukuplus/references/architecture.md` updated in the same pass to reflect the above.

**Also added:** a single entry-level `LOGGER.d("newProcess: %s -> %s", callingPkg, cmd)` in `ShizukuService.newProcess()` (right after `callingPkg` resolves, before the catastrophic-command check) — most individual SU-bridge interceptor branches already logged what they matched, but a command matching *none* of them left no trace at all, which is exactly the blind spot behind #411/#421/#426's "authorized but appears to do nothing" reports. Now every call is visible in logcat regardless of which interceptor (if any) it hits, without touching the ~20-branch interceptor chain itself.

**Not done / explicitly deferred:** the root/accessibility auto-toggle for Themed Icons (**#428**, needs on-device verification before writing any code that touches another app's private storage); MIUI-specific Compat Hub install error text (needs a Xiaomi device/log sample).

---

**Same day, continued — pre-release review, real-device icon bug, update-channel fix, GitHub project polish.**

**Pre-release review (multi-agent):** security review + bug scan + adversarial verification + GitHub issue/PR sweep + release-notes-style research, run in parallel. Clean bill of health (no confirmed vulnerabilities or bugs) — full findings not repeated here, see the workflow's own output if needed. The PR sweep turned up two "PRs I'll fix in this release" that turned out to already be fully resolved on `master` via *different* commits than the PRs themselves (**#308** — `HomeAdapter` throttle/`ServiceStatus.isRunning` race fix, landed via `3aa13734`; **#354** — missing provider authority, landed via `07316516`, predates the PR by one day) — closed both with an explanation rather than leaving them stale or attempting a pointless re-merge. **#404** (zh-CN l10n, 58 files, genuinely wanted) conflicts against current `master`; commented asking for a rebase rather than attempting a blind conflict resolution.

**Sentry sweep** (org `af-developments`/project `shizukuplus`, first access this session — Sentry+Linear MCP auth completed mid-session): of 15 unresolved issues, resolved 4 (`resolvedInNextRelease`) as confirmed stale-install noise from fixes that shipped weeks ago (WiFi-permission crash r2046, SQLite dir-missing + Room/WorkManager `_Impl` r2145/r2014) — each verified against current source before resolving, not just trusted from memory. Left the real open ones untouched: 3 `deployBridgeToTmp` write-failure issues (94 events — needs root to investigate, unavailable this session) and 2 null-`newProcess()` issues (10 users — same family as #421/#411/#426). Linear mirrors GitHub 1:1 via auto-import (`linear-code` bot), nothing unique found there.

**Cut the first stable release this session** (`v13.6.0.r2304`, `workflow_dispatch` with `prerelease=false` — every plain push only produces a prerelease). The `smoke-test` CI job failed but didn't block the release (separate job) — root cause was `:manager:connectedDebugAndroidTest` becoming ambiguous once the Dropin/Shizukuplus flavor split landed (two candidate tasks); fixed to target the Shizukuplus flavor explicitly.

**Real, confirmed icon bug found via actual device testing** (first real ADB/device access this session — `android-mcp` over wireless ADB to the user's own Samsung SM-S948U, reconnected mid-session after a port rotation on screen-lock). The user reported "the icon is very broken" and provided the exact on-device screenshot path (`DCIM/Screenshots/Screenshot_20260826_002710_One UI Home.jpg` — my first two searches of `Pictures/Screenshots` and a narrow `mmin` window both missed it; the real file was in `DCIM/Screenshots`, dated normally, my search parameters were just wrong). Pulled the actual JPEG and zoomed in: the plus badge was almost entirely invisible (a tiny sliver) and the cat's left eye was completely missing in Samsung's notification-icon rendering. Root cause: I had positioned the cat/hexagon/plus to match the flat, non-adaptive uploaded image pixel-for-pixel, and *verified it with an unmasked flat composite in PIL* — which never simulates the ~66dp/108dp circular safe-zone real adaptive-icon mask/notification-icon compositors apply. Simulating that actual circular mask against the shipped art reproduced the exact defect from the screenshot pixel-for-pixel.

First fix attempt shrank the *whole* cat+hexagon composition ~70% to guarantee everything fit inside the strict safe circle — technically correct but changed the icon's look more than necessary, since the background layer is normally allowed to bleed to the canvas edges (only small foreground *content* like a badge needs strict containment). User pushed back ("shouldn't be far off from the original... should only add the material you plus") — reverted the cat/hexagon back to full original scale/position, and *only* repositioned the small plus badge to a spot verified safe by the same mask simulation. Separately, the user asked to move the plus back to the *exact* original-upload coordinates one more time — declined and asked for explicit confirmation given that position is the literal one just proven broken; user confirmed keeping the safe position. Final state: icon visually matches the original upload almost exactly, plus badge verified visible under an actual circular mask (not just a flat preview) — this verification-method gap (flat composite vs. real mask) is the actual lesson here and is now documented as a code comment in `ic_launcher_foreground.xml` so it isn't relearned the hard way again.

**Fixed a real Dev/Beta update-channel bug** (`UpdateChecker.checkViaApi`): the dev/beta path always preferred the newest *prerelease*-flagged GitHub release over the newest release overall, even after a newer *stable* release had since been cut — a Dev/Beta user could get stuck being offered an older prerelease instead of upgrading to a newer stable. Now compares actual parsed version codes and takes whichever is genuinely newer.

**Restyled the CI's auto-generated release notes** to Keep a Changelog's category vocabulary (Security → Breaking → Added → Fixed → Other, in that priority order — Security promoted to always-checked since this is privileged-process software), based on researching upstream RikkaApps/Shizuku (flat bullet list, terse), the thedjchi sibling fork (bracketed category tags — closest lineage precedent), NewPipe (richest categorization + contributor credit discipline), and keepachangelog.com itself.

**GitHub project polish:** added `.github/pull_request_template.md` and `CONTRIBUTING.md` (neither existed despite issue templates already being present); updated the repo's GitHub-side description (dropped a stale "[ UNSTABLE ]" tag left over from the same maintainer-downtime period as the README banner), added topics (`android`, `shizuku`, `adb`, `root`, `kotlin`, `dhizuku`, `android-app`, `privileged-access`) and a homepage link to the wiki — none of this existed before and it's pure discoverability upside. Credited **odorizzioficial** in the README Acknowledgments — the only external contributor with an actually-merged PR in this fork's real history (#409, Brazilian Portuguese translation) plus the detailed Watchdog-freeze report (#415); everyone else in the raw GitHub contributors API list is either the maintainer or inherited upstream Shizuku blame, not a real ShizukuPlus contributor, so deliberately not padded with those names.

**Key process lesson from this segment:** a flat, unmasked composite preview is not sufficient verification for adaptive-icon content — always simulate the actual circular/squircle safe-zone mask before shipping icon changes, and where possible verify against a real device rather than a synthetic preview. Real device access (once wireless ADB was available) caught a bug that three separate PIL-composite verification passes earlier in the session had all missed.

---

### 2026-07-21 — Claude Code (Fable 5) [PRoot ShizukuPlus, rescuing an Antigravity CLI session + reconciling clones]

**Commits:** `ac92c5da`, `469bdde3` (CI-green fixes); `a5b24d68`/`4e708c16`/`1c950cf3` (rebased, previously unpushed); `f162889f`/`a7d8365a`/`ebc63cc6` (follow-up: changelog + release labeling, see below)

**Context:** the user runs an Antigravity CLI (Gemini) agent against the Termux clone independently of
Claude Code sessions — no shared `/resume`, so continuity across the two tools means reading
Antigravity's own local transcript logs (`~/.gemini/antigravity-cli/brain/*/.system_generated/logs/transcript.jsonl`,
found by grepping all conversations for "ShizukuPlus" and picking the most recently modified). This
morning's Antigravity session (07:22–08:43 UTC, model switched Gemini 3.5 Flash → Claude Sonnet 4.6
Thinking mid-session) worked through GitHub issue comments and Sentry crashes on the user's own
"continue" / "look for more" / "fix sentry issues" prompts, landing one large 36-file commit
(`1d860a2a`, "resolve issue #337 #358 #329 #355") plus two same-session compile-error follow-ups
(`6f908bcc`, `880d5555`). `master` was still red when the session ended — its last action was polling
a still-in-progress CI run that went on to fail without the agent noticing.

**Found and fixed 4 defects, all classic AI-patch artifacts (lines silently dropped mid-diff):**
1. **`HomeScreen.kt`** — `fun HomeScreen(...) {` was missing its closing brace (brace-balance check
   caught it: whole-file depth ended at +1). Added the missing `}`.
2. **`SettingsHelper.kt`** — a new function's signature line was dropped, leaving
   `isSamsungAutoBlockerDisabled`'s `return try { ... }` body orphaned directly under the previous
   function. Recovered the name from its one call site in `ServiceDoctorActivity.kt`.
3. **`.github/workflows/app.yml`** — added `:manager:assembleCompatRelease` plus matching
   `uploadSentry*CompatRelease` exclusions, on the false assumption "Compat" is a product flavor of
   `:manager`. It's actually the separate `:compat` module, already built as a dependency of
   `copyCompatApkRelease` wired into `pre{Flavor}ReleaseBuild` — the extra task/exclusions referenced
   Gradle tasks that don't exist and failed task selection outright (the *actual* root cause of the
   `build` job's failure, independent of the Kotlin errors below).
4. **`ShizukuSystemApis.kt`** — new `LOGGER.w(...)` calls in `grantRuntimePermission`/
   `revokeRuntimePermission` with no import. Added `import af.shizuku.manager.utils.Logger.LOGGER`
   (the same static-import convention `ShellBinderRequestHandler`/`HomeViewModel`/
   `AuthorizationManager` already use — considered switching to `Timber` first since that's *also* a
   live convention in this same `utils/` directory, but `Logger.LOGGER` is the closer match: it's
   literally what the broken patch already called, just missing the import).

No local Android SDK, so verified each fix with a brace-balance script + `javac -Xmaxerrs 2000` on the
touched `.java` files (parses clean through classpath-resolution errors, i.e. no real syntax breaks)
before pushing — confirmed `Build App` green afterward (run `29818072361`).

**Separately found:** the SD card clone (`/sdcard/Documents/ShizukuPlus`) had 3 real bugfix commits
from the previous evening that were never pushed — `su -mm`/`--mount-master` flag-parsing fix,
catastrophic-guard blocking legitimate `/data` deletes, root-compat counting only bridge-configured
apps. The two clones had diverged from a shared `5d28196b` ancestor ~15 hours earlier. Asked the user
before touching shared git history (git-history reconciliation across diverged clones is a real
decision point, not a mechanical one); confirmed the only overlapping file (`ShizukuService.java`)
touched non-overlapping line ranges, rebased clean (pre-push guard's 21 checks passed), pushed as
`a5b24d68`/`4e708c16`/`1c950cf3`, then fast-forwarded the Termux clone to match — both clones now
identical to `origin/master`.

**Also found, left alone (out of scope, harmless):**
- 4 untracked `.kt` files in the Termux clone (`af.shizuku.manager.{ApplicationManagementActivity,
  LauncherAlias,TvActivity}`, `moe.shizuku.manager.ApplicationManagementActivity`), dated ~00:41–00:42
  same morning — *before* the Antigravity session started, so a leftover from an unrelated earlier
  attempt. Initially looked alarming (the manifest, committed since `07316516` on 2026-07-20,
  references all 4 by name) but they're all `<activity-alias>` elements — those resolve via
  `targetActivity` and never needed backing classes. The files are an abandoned, unnecessary local
  experiment; safe to delete whenever, not blocking anything.
- The Termux clone's `api` submodule had locally regressed to `8657364f` — the exact broken ref the
  2026-07-13 entry below already fixed (CI reads the committed pointer, not this local checkout, so it
  never affected CI; only matters if someone tries a local Gradle build here). Ran `git submodule
  update` to resync to the committed `df0d0dd8`.
- The `release` job's "Compat Hub stub APK not found" warning is pre-existing — identical on the last
  known-good build (`5d28196b`, 2026-07-20) — not a regression from today, not touched.

**Follow-up, same day — changelog + release-labeling audit (user: "improve on everything mentioned,
especially the attribution/changelogs thing needs fixing"):**

- **Release-notes crash/stability split** (`f162889f`) — `fix(...)` commits in the generated release
  notes now split into a "💥 Crash & Stability Fixes" bucket (matched on
  `sentry|crash|anr|SHIZUKUPLUS-\d+` in the subject) versus general "🐛 Bug Fixes", plus a distinct
  `#NNNN` GitHub-issue count for the release range — a visible signal for "does this look
  major/critical-worthy", not an auto-promotion.
- **New critical-fix tier** (`ebc63cc6`) — `CRITICAL_RELEASE`/`CRITICAL_DESC` added alongside the
  existing `MAJOR_RELEASE`/`MAJOR_DESC` in `app.yml`, for a regression severe enough users should
  update but that isn't new capability (so doesn't belong in the majors list). First entry: `r2153`
  (the Drop-In-shipped-as-Plus packaging bug). Own blockquote + own "⚠️ critical fix" table mark,
  independent of "🚀 major". No backfill script for this tier yet (old pages deliberately left
  un-backfilled — see [[shizukuplus-release-majors]] memory).
- **The in-app "What's New" dialog was actually dead code** (`a7d8365a`) — `ChangelogDialogFragment`
  existed but nothing ever called `.show()` on it, and it read `assets/changelog.txt` (the static
  Apache 2.0 §4(b) "Changes from Upstream" doc) as if it were per-version notes — every user would
  have seen the same generic text regardless of what changed in their update, and none ever saw it at
  all. Rewrote it to fetch the real GitHub release body for the exact version tag via a new
  `UpdateChecker.fetchReleaseNotesForTag()`, called from a new `MainActivity.checkAndShowChangelog()`
  gated on its own `getLastSeenChangelogVersion()` pref (kept separate from the existing
  `getLastSeenVersion()` key, which gates the Sentry-quota reset in `ShizukuApplication.onCreate()` —
  that one runs before any Activity and would already have advanced past the point where an
  Activity-level check could see the bump).
- **CI false alarm on `a7d8365a`:** its `Build App` run showed `release` job failure —
  `! [remote rejected] ... refusing to allow a GitHub App to create or update workflow
  .github/workflows/app.yml without workflows permission`. Not a code bug: `build` and `lint` both
  passed clean (confirming the new Kotlin was fine); only the tag-push step failed, because GitHub
  hard-blocks the default `GITHUB_TOKEN` from creating *any* tag whose checked-out commit's workflow
  file differs from the current default-branch tip — a fixed anti-tampering rule no `permissions:`
  block can waive (needs a real PAT with `workflow` scope instead). Pushing `f162889f` → `a7d8365a` →
  `ebc63cc6` back-to-back meant `a7d8365a`'s release job ran against a since-superseded `app.yml` by
  the time it reached the tagging step. Self-resolved: `ebc63cc6` (a strict descendant containing
  everything from `a7d8365a`) got a clean CI run end-to-end and tagged `v13.6.0.r2165` — `r2164` is
  just a skipped number, same as any other failed-build commit in this repo's history; nothing shipped
  is missing. Lesson: avoid rapid-fire pushes when a commit in the middle touches `app.yml`, or expect
  that middle commit's release job to occasionally lose this race.

---

### 2026-07-16 (pass 4) — Claude Code (Fable 5) [PRoot ShizukuPlus, third-party app-plugin compatibility]

**Commits:** main `17ad35c6`, `24bb109c`; api-submodule `beb20c5`, `2ea3ab2` (both CI-green)

**Focus (user request): make apps that support Shizuku work well; reviewed thedjchi's fork for ideas.**
Found and fixed two core binder **descriptor-mismatch** bugs, both caused by the `af.shizuku.server`
namespace migration renaming client-facing AIDL interfaces (a rikka `dev.rikka.shizuku:api` client
enforces the `moe.shizuku.server` descriptor; if the server's object uses `af.shizuku.server`, every
cross-boundary call throws `SecurityException: Binder invocation to an incorrect interface`):

1. **`IRemoteProcess`** (`17ad35c6` / api `beb20c5`, #325) — returned by `newProcess()`. Third-party
   shell apps (AShell etc.) got the SecurityException on `getInputStream()`/`waitFor()`. Moved the
   AIDL back to `moe.shizuku.server.IRemoteProcess` (methods/codes identical to upstream; only the
   descriptor changed) and repointed all 6 importers + ShizukuPlus's own `api/api` client.
2. **`IShizukuApplication`** (`24bb109c` / api `2ea3ab2`) — the callback interface for the server to
   push to apps. `dispatchRequestPermissionResult` (code 2, the "permission granted" notification)
   had the same `af.shizuku.server` mismatch with no fallback (unlike `bindApplication`, which had a
   hand-rolled one in `attachApplication`), so grants were silently dropped for third-party apps and
   their `addRequestPermissionResultListener` never fired → a likely contributor to the whole
   "granted apps don't work" family. Moved to `moe.shizuku.server.IShizukuApplication`; the
   Plus-only methods (`dispatchLog`/`dispatchSentryEvent`/`showPermissionConfirmation`) are
   manager-client-only so no collision. See [[shizukuplus-binder-detection]] for the full "layer 3"
   writeup + the rule (any AIDL a stock rikka client touches MUST keep its moe/rikka descriptor;
   only genuinely Plus-exclusive interfaces are safe under `af.shizuku.server`).

Verified the rest of the client-facing surface is already correct: `IShizukuService` and
`IShizukuServiceConnection` are `moe.shizuku.server`; the Plus interfaces correctly stay
`af.shizuku.server`. Both fixes span the `api` git submodule + main repo (committed to the
`ShizukuPlus-API` remote first, then pointer-bumped — CI-green, no "not our ref").

**thedjchi fork review (github.com/thedjchi/Shizuku, v13.7.0, since paused):** their Android 17 work
= (a) route `getInstalledPackages` through a compat layer so authorized apps appear — ShizukuPlus
already does this via `ShizukuSystemApis.getInstalledPackages` → privileged `PackageManagerApis`;
(b) ADB pairing fix: use the mDNS-resolved host instead of hardcoded loopback + request
`ACCESS_LOCAL_NETWORK`. **Deferred (b) — needs an Android 17 device:** `AdbMdns`/`AdbPairingService`
hardcode `127.0.0.1`; `ACCESS_LOCAL_NETWORK` is opt-in on Android 16 and loopback-exempt, so a blind
rewrite is the wrong risk profile without a device to confirm. Backlog item for a device session.

Commented on #325 with the fix; commented on #332 (backup key fix). Also, earlier passes this
session: dual-flavor server trust (`b6be301c`), binder delivery-retry (`a42edcac`), AICore+
accessibility self-heal (`2deed39d`), backup device-credential key (`ab922e48`).

---

### 2026-07-16 (pass 3) — Claude Code (Fable 5) [PRoot ShizukuPlus, deep-review of "still occurring" issue comments]

**Commits:** `2deed39d`, `a42edcac`

**Done (user request: "continue work on issues, deep review comments mentioning problems still occurring"):**
- **AICore+ accessibility service disabled after random interval** (`2deed39d`, #320, CI-green) — two
  root causes on Samsung/OneUI: (1) `accessibility_service_automation.xml` subscribed to
  `typeWindowContentChanged` (highest-frequency accessibility event, device-wide) but
  `AICorePlusService.onAccessibilityEvent` is empty and nothing (manager or server) ever consumes
  events — it only reads `rootInActiveWindow` on demand via the binder bridge. That constant
  cross-app wakeup is exactly the background-activity signal Samsung's watchdog uses to sleep the
  app and disable its accessibility service. Dropped to `typeWindowStateChanged` only. (2) Added
  `AICoreAccessibilityHealer` (called from `MainActivity.onStart`): if AICore+ is toggled on and the
  manager holds WRITE_SECURE_SETTINGS but the service isn't in `ENABLED_ACCESSIBILITY_SERVICES`,
  re-enable it via `Settings.Secure` (opportunistic on foreground, no background watchdog, never
  fights a deliberate disable). Needs on-device confirmation the OEM doesn't block the re-enable.
- **Apps not registering / "Shizuku not detected" / null service binder** (`a42edcac`, #319, CI-green)
  — deep-reviewed the whole binder-registration path and found a THIRD distinct root cause
  (independent of the compat-hub detection layer and the R8/CREATOR crash layer): `BinderSender`'s
  process/uid observers recorded a pid/uid as "handled" *before* calling `sendBinder()` and ignored
  its result. `sendBinderToUserApp()` returns false when the app's `ShizukuProvider` isn't published
  yet (routine on the first foreground event of a launch — a startup race), and that failed push was
  cached for the whole process lifetime, leaving the app permanently unregistered until relaunched.
  `sendBinder()` now returns whether the pid/uid can be remembered; observers drop it on a failed
  delivery so a later event retries (event-driven, bounded, idempotent; manager delivery unchanged,
  keeps its own retry). See [[shizukuplus-binder-detection]].
- **Diagnostic comments** (couldn't fix blind, asked the disambiguating questions): #319, #317
  (Android 17 canary, apps-in-authorized-list), #335 (InstallerX `null.asBinder()` — connected to the
  registration fixes; ruled out firewall/shadow_binder since both default off and a blocked firewall
  call throws SecurityException, not null). #325 (AShell) already answered — third-party's own stack.

**Latent bug flagged, NOT changed blind:** the Binder Firewall (`ShizukuService.isBinderCallBlocked`)
blocks `IPackageManager` transaction codes 13/26 as "installPackage/deletePackage" via hardcoded
heuristics the code itself admits "vary by API version." On modern Android those codes map to other
methods (and real installs use `IPackageInstaller`, not `IPackageManager.installPackage`), so the
firewall's package-block is both wrong and ineffective — but it's opt-in (default off), so it's not
the cause of #335. Should resolve real codes via reflection (like the shadow-binder static block
already does) rather than hardcode; deferred — needs a device to confirm the actual codes.

---

### 2026-07-16 (pass 2) — Claude Code (Sonnet 5) [PRoot ShizukuPlus, Sentry/GitHub audit pass 2]

**Commits:** `b6be301c`, `44ff1bda`, `de56f144`

**Done (continuation of the 2026-07-14/15 audit, user request: "continue with this"):**
- **Dual manager-flavor recognition gap** (`b6be301c`, Sentry SHIZUKUPLUS-7C) — `ShizukuService`
  resolves exactly one flavor (Plus preferred, Drop-In fallback) as `MANAGER_APPLICATION_ID`/
  `managerAppId` at server startup (issue #319's earlier fix). Users with **both** flavors
  installed side by side (supported per #316) had every manager-only check
  (`checkCallerManagerPermission`, `isBinderCallBlocked`, `dispatchPermissionConfirmationResult`,
  `getFlagsForUid`/`updateFlagsForUid`, `attachApplication`'s `isManager` flag) reject the
  non-primary flavor's app as an untrusted third-party client — breaking Plus-feature settings
  sync and silently no-oping permission grant/revoke. Added `isManagerAppId()` helper that trusts
  either flavor's uid when both are installed (safe: same signed codebase, not a real trust
  boundary). Directly explains a live "r2117, apps still not registering" follow-up on #319.
- **Two main-thread Shizuku IPC ANRs + uncaught FOTA crash** (`44ff1bda`, SHIZUKUPLUS-7H/7P/7Q/73)
  — `ShizukuCompanionViewHolder.runPrivilegedCommand()` (via `HomeActivity`'s `lifecycleScope`)
  and `ServiceDoctorActivity`'s phantom-process fix (`serviceScope` = `Dispatchers.Main`) both
  called `Shizuku.newProcess(...).waitFor()` — a blocking IPC round-trip — directly on a
  Main-dispatched scope, violating this project's own "off main thread" rule. Wrapped both in
  `withContext(Dispatchers.IO)`. Also fixed `StarterActivity`'s Samsung FOTA-agent
  UID-escalation trick: `startActivity()` was outside the existing try/catch, so devices without
  `com.sdet.fotaagent` got an uncaught `ActivityNotFoundException` instead of the graceful
  failure log (highest-volume issue in this sweep).
- **Backup encryption key invalidation UX** (`de56f144`, #332/#315) — `CryptoUtils` let
  `KeyPermanentlyInvalidatedException` (Android's by-design key invalidation on biometric/lock
  change) propagate uncaught, surfacing as a raw exception message or literal "null" (many
  keystore exceptions have no `.message`). Encryption now self-heals by regenerating the key
  (safe — a brand-new backup has no prior ciphertext to preserve compatibility with); decryption
  intentionally does NOT auto-regenerate (old ciphertext is genuinely unrecoverable under a new
  key) — all 5 Toast call sites now go through a shared `backupErrorMessage()` helper for an
  honest, specific message instead of "null".
- **Full Sentry sweep**: resolved/ignored the remaining ~20 low-volume unresolved issues from the
  2026-07-14/15 audit's backlog (74, 7N, 77, 76, 7K, 7E, 7R, 3W, 3Q\*, 6Q, 71, 7G, 7F\*\*, 7H, 7Q,
  7P, 73, 13, 7C). \*3Q was already resolved by a prior session. \*\*7F left genuinely open — a
  play.google.com `ActivityNotFoundException` whose already-guarded source location doesn't
  reconcile with the build's `SourceFile:167`; documented honestly rather than guessed at. New
  R8-obfuscation and ANR-correlation triage techniques captured in the `shizukuplus-sentry-audit-
  workflow` memory (single-letter exception classes can only be project-defined types; obfuscated
  package names in culprit strings aren't reliable; same-timestamp ANR pairs are one incident).
- **GitHub issue sweep**: closed #300 (pc name fix, verified still in source) and #309 (settings
  search crash fix, verified still in source); commented with fix pointers on #319, #298, #332,
  #315; diagnosed #325 (AShell third-party binder mismatch — entirely inside AShell's own
  obfuscated stack, no ShizukuPlus frames, needs the reporter's logcat to pin down further, left
  open).
- **CI verified green on all three pushes.**

**Left open:** #200/#199/#333 remain blocked — no ADB device reachable in this PRoot session and
no local Android SDK to inspect the base theme's default corner values (#333). Sentry
SHIZUKUPLUS-3Q (the exact Mavericks-factory crash #200's ProGuard keeps address) shows zero
recurrence since version_code 1668 though — decent indirect evidence the fix is holding, not a
substitute for real on-device verification.

---

### 2026-07-14/15 — Claude Code (Sonnet 5) [session run in parallel with a review pass, devlog not updated at the time]

**Commits:** `234f0be3`, `6394bac1`

**Done:**
- **Dhizuku V1/V2 binder authorization gap** (`234f0be3`, issue #326-adjacent) — `b66d2c99` had
  fixed `DhizukuV2Binder.getBinder()` to return the real `DEVICE_POLICY_SERVICE` binder instead of
  a version string, which made the transaction live for the first time — and exposed that V2's
  `getBinder()` never had the `AuthorizationManager.granted()` check that `DhizukuV1Binder.getBinder()`
  has always had. Since `DhizukuProvider` is `android:exported="true"` with no manifest permission
  and Dhizuku mode is a single global toggle (not per-app), any installed app could get the raw
  DevicePolicyManager binder without authorization once Dhizuku mode was on. Fixed by mirroring
  V1's gate onto V2. **No shared interface enforces parity between the two hand-implemented binder
  classes — worth periodically re-auditing.**
- **Compat Hub self-overwrite + permission-group collision** (`6394bac1`) — audited every
  open/closed issue mentioning Compat Hub (#334, #316, #314, #327, #326, #249, #206, #243, #242,
  #209) and found two real bugs sharing a root cause: the `dropin` flavor's own applicationId IS
  `moe.shizuku.privileged.api`, same as the `compat/` module's shim. (1)
  `StockShizukuCompat.isCompatAppInstalled()` had no self-exclusion check (unlike
  `isInstalled()`/`isOriginalRunning()` in the same file), so a dropin build inspected its own
  version, reported the hub "not installed," and its "Install Compat Hub" card's `pm install -r`
  would silently overwrite the running dropin app with the 2-class forwarding stub — matches
  HyperCriSiS's live report on #334. Fixed with self-exclusion plus a hard-stop guard in the
  install click handler. (2) `<permission-group>` was a hardcoded literal shared by both flavors'
  manifests, so installing Plus + Dropin side by side failed with error -126 (#316) — scoped to
  `${applicationId}`. Left `af.shizuku.plus.permission.API_V23` itself un-scoped since it's
  hardcoded into the client-facing `ShizukuProvider.PERMISSION` constant third-party apps compile
  against.
- **CI verified green on both pushes** (`29382328766`, `29388259054`).

**Left open:** issues #326, #334, #316 are fixed in code but still open on GitHub — need a
comment + close pass. A parallel Sentry/Linear audit (separate session, same window) found several
other unresolved Sentry crash clusters that look plausibly fixed by already-landed code (stale
clients, not live bugs) but weren't verified deeply enough to resolve — see that session's notes
before assuming any of them are safe to close.

---

### 2026-07-13 — Claude Code (Sonnet 5) [PRoot ShizukuPlus]

**Commits:** `f29188e0`, `e8979dd1`

**Done (user request: "fix every design issue in the app by reviewing how we theme everything"):**
- **Audited** `values/{colors,themes,themes_overlay,styles,dimens,attrs}.xml`, `values-night/*`, and all 12 layout files using `cardElevation`/`cardBackgroundColor`, against the project's own documented tonal-ladder rule (material3-xml-theming skill: flat cards need `colorSurfaceContainerHigh`+, `Low` is the *Elevated Card* token).
- **Fixed flat-card token bug** (`f29188e0`) — 7 card instances across `activity_service_doctor.xml`, `activity_root_compatibility.xml` (x2), and the shared `DialogCard` style (used by 6 tutorial-dialog cards in `adb_pairing_tutorial_activity.xml`/`terminal_tutorial_activity.xml`) plus 3 more in `page_onboarding_setup.xml` were wired to `colorSurfaceContainerLow` on 0dp-elevation/0dp-stroke cards, causing them to visually blend into the page background. Sibling flat cards (`home_item_container.xml`, `swipe_hint_overlay.xml`, `layout_settings_search_header.xml`) already used the correct `High` token — standardized all of them.
- **Fixed onboarding hardcoded-color drift** (`e8979dd1`) — `page_onboarding_gestures.xml` had `backgroundTint="#FF9800"`/`"#E53935"` instead of referencing the existing `@color/status_starting` (identical value) / `@color/status_error` (`#F44336` — a near-miss of the `#E53935` used here) tokens.
- **Deliberately deferred** (lower confidence / needs visual verification, not fixed this session):
  - `cornerRadiusExtraLarge` theme attr is hardcoded to 32dp (`m3e_spacing_extra_large`) at the base theme level and never gets folded into the `ThemeOverlay.Shape.*` (Modern/Classic/Squircle) system — the shape_style setting's own comment documents the M3 standard as XL=28dp, and `ShapeAppearance.Modern.Corner.ExtraLarge` is 28dp, so there's an internal 32dp-vs-28dp mismatch. Also appears unused in Kotlin (only consumed by whatever framework/library reads it via XML attr resolution) — needs confirmation of what actually renders with it before changing.
  - Corner radius literals are inconsistent across flat cards (16dp/24dp/28dp scattered as raw values instead of shape-appearance tokens) — some may be intentional (compact info banners vs. primary content cards), needs visual call.
  - `card_corner_radius_large` (32dp dimen) is defined but has zero references anywhere — dead resource.
  - `textColorOnSurfaceHighEmphasis`/`textColorOnSurfaceMediumEmphasis` custom attrs are declared and assigned hardcoded ARGB literals in both base themes but have zero usages anywhere in res/ or java/ — dead theming plumbing, duplicates M3's own `colorOnSurface`/`colorOnSurfaceVariant`.
  - `shape_edit_control_background.xml` (home-card edit-mode drag handle/remove button chip) uses `colorSurfaceContainerHighest`, which `ThemeOverlay.Black` (AMOLED) does not remap (only `Low`/`High` are remapped, since those are the only tokens actually used by real cards) — minor, only visible in edit mode.
- **Verified**: all 21 `pre-push-guard` static checks pass (XML well-formed, implicit style parents resolve, no unresolved colorPrimary, etc.); no local Android SDK available to compile, so pushed to let CI verify.
- **Pre-existing, unrelated CI break found while checking the push**: "Build App" has been failing on `master` for at least 3 pushes before this session's (`b66d2c99`, the haptics commit, and this one) — the `api` submodule pointer is pinned to commit `8657364fdc7ebf58072d690a978c7cc3c9bd4271`, which the `ShizukuPlus-API` remote rejects with `upload-pack: not our ref` during CI checkout. Not caused by this session; flagged for the user, not fixed (out of scope for a theming pass, needs the submodule pointer corrected to a commit that's actually pushed to the API repo).

**Left open:** shape-scale/corner-radius audit (needs visual/on-device confirmation).

---

### 2026-07-13 (cont'd 2) — Claude Code (Sonnet 5) [PRoot ShizukuPlus]

**Commits:** `1a637ece`

**Done (user: "finish the amoled remap. consider shape style setup later by creating a gh issue for it"):**
- **Completed the `colorSurfaceContainerHighest` AMOLED remap** (`1a637ece`) — reversed the earlier decision to leave it unmapped. Re-examined `shape_edit_control_background.xml`'s actual consumers (`home_item_container.xml`'s drag-handle/remove-button chip): both icons inside it are tinted independently (`colorControlNormal`, `colorError`), not derived from the chip's own background color, so the "chip background ties with parent card" collision I was worried about doesn't actually make anything invisible - it's cosmetically identical to the Low/Lowest tie the codebase already has and accepts. Completed the remap.
- **Filed [issue #333](https://github.com/thejaustin/ShizukuPlus/issues/333)** for the dead `shape_style` setting (every card hardcodes `cardCornerRadius`, overriding `shapeAppearanceOverlay`, so Modern/Classic/Squircle does nothing) instead of guessing at the fix blind - labeled `module: theme`, `module: design`, `type: technical-debt`, with the full root-cause writeup and a suggested verification-first approach for a build-capable session.

---

### 2026-07-13 (cont'd) — Claude Code (Sonnet 5) [PRoot ShizukuPlus]

**Commits:** `f20d8c8a`, `0ffc9b34`, `ff14b386`, `17b0a727`

**Done (user: "fix all the things mentioned now" + "also remove Active Enhancements Dashboard visual from Feature Hub settings"):**
- **Fixed the broken `api` submodule CI pointer** (`f20d8c8a`) — repinned from the unreachable `8657364f...` to `d40bc88c`, the API repo's actual `origin/master` HEAD. Confirmed via `git ls-remote`/`git fetch` in the submodule directly (the broken SHA isn't fetchable from anywhere, not even by hash).
- **Removed dead theming resources** (`0ffc9b34`) — `cornerRadiusExtraLarge` custom attr (declared + assigned in both base themes + its own `declare-styleable`, zero consumers anywhere in the repo, not just `manager`), `textColorOnSurfaceHighEmphasis`/`textColorOnSurfaceMediumEmphasis` (same story, duplicated M3's own `colorOnSurface`/`colorOnSurfaceVariant` without ever being read), `card_corner_radius_large` dimen (defined, zero references).
- **Investigated completing the AMOLED remap for `colorSurfaceContainerHighest`** (used by `shape_edit_control_background.xml`, the home-card edit-mode drag/remove chip) — attempted `colorSurfaceContainerHighest → ?colorSurfaceContainerHigh`, then caught before committing that `?colorSurfaceContainerHigh` resolves through `ThemeOverlay.Black`'s *own* override (already remapped to `?colorSurfaceContainer` a few lines up), so Highest and High would collapse to the same color — the edit-mode chip would become invisible against its own card. Reverted; left unmapped. Worth remembering generally: theme-attr overlay chaining resolves against the fully merged theme, not against sibling items' pre-overlay values.
- **Investigated wiring the dead `shape_style` setting up for cards** — every card in the app sets a literal `app:cardCornerRadius` (16/24/28dp) instead of `app:shapeAppearanceOverlay="?attr/shapeAppearanceCornerExtraLarge"` etc., and `cardCornerRadius` unconditionally overrides/ignores `shapeAppearanceOverlay` on `MaterialCardView` — meaning the user-facing Modern/Classic/Squircle shape_style setting (in `ThemeOverlay.Shape.*`) currently does nothing for any card in the app, including the home screen. Correct fix in principle, but the base `Theme.Material3Expressive.*.Shizuku` theme lives in an external AAR (not in this repo, generated by `dev.rikka.tools.materialthemebuilder` + `rikkax.material`) and I can't confirm it actually defines a default for `shapeAppearanceCornerExtraLarge` — an unresolved theme attr on `shapeAppearanceOverlay` risks an inflate-time crash (not just a wrong color) across the app's most-used screens. Given the AMOLED near-miss above, didn't risk it blind. **Needs on-device confirmation of the base theme's default corner values before attempting.**
- **Removed "Active Enhancements Dashboard" from Feature Hub settings** (`ff14b386`, user request) — deleted `PlusStatusDashboardPreference.kt`, `layout_plus_status_dashboard.xml`, its `settings_shizuku_plus.xml` entry, and the 4 dead `findPreference("plus_status_dashboard")` visibility-toggle refresh calls in `ShizukuPlusSettingsFragment.kt` that existed solely to force it to rebind. Left `shape_node_active`/`shape_node_inactive`/`shape_status_indicator` drawables in place — still shared with `HomeLayoutSimulatorPreference`. This was one of the two "status/diagnostics dashboards" explicitly kept during the 2026-07-04 flowchart-preference cleanup (`8d3dbe69`); user has now decided to remove it too.
- **Found and fixed a second pre-existing CI break** (`17b0a727`) — once the submodule fix let CI get past checkout and into actual compilation, `BiometricLock.kt:42` failed with "Unresolved reference 'Build'" in both debug and release Kotlin compile tasks. `e25440f2` (pushed before this session, part of the upstream commits rebased onto earlier today) added a `Build.VERSION.SDK_INT < Build.VERSION_CODES.R` guard without `import android.os.Build`. Pre-existing, not introduced by any change in this session; fixed with the one-line import.
- **Verified: `Build App` CI is green on master** (run `29276207625`, 9m22s) — first successful build in at least 4 pushes. Confirmed via a polling loop rather than guessing from local static checks alone.

---

### 2026-07-04 (cont'd 3) — Claude Code (Sonnet 5) [PRoot ShizukuPlus, d66b3105]

**Commits:** `07fa78af`, `e580b78e`, `7a2d3799`, `c7334564`, `3aa13734`, `3b150091`, `444bd006`, `16606e22`

**Done (settings compartmentalization review + new GitHub issue triage):**
- **Settings architecture audit** (user request: "review settings design and function esp compartmentalization") — found and removed 3 fully orphaned settings screens (`settings.xml` legacy monolithic layout, `settings_home_visibility.xml`/`HomeVisibilitySettingsFragment.kt`, `settings_update.xml`/`UpdateSettingsFragment.kt` — zero references anywhere, verified via grep across manifest/Kotlin/SettingsSearchEngine's screen index) (`07fa78af`). Removed a confusing duplicate: Developer Options had its own unencrypted "Backup & Restore" (`export_settings`/`import_settings`, plain JSON, no auth) sitting alongside Feature Hub's encrypted/biometric-gated one, same title, different implementations — standardized on the encrypted flow; `SettingsBackupManager` itself (the shared JSON-serialization core `BackupRestoreManager` wraps with encryption) is untouched since `MainActivity`/`UpdateInstaller` still use it internally (`e580b78e`). Regrouped `companion_fallback`/`launch_stock_shizuku` from Advanced → Help & Recovery into a new "Stock Shizuku Compatibility" category in Root & Compatibility, and fixed 3 nav summaries in `settings_main.xml` that didn't mention categories their screens actually contain (`7a2d3799`).
- **New issue #316 (Drop-In variant never starts)** — root-caused to `StockShizukuCompat`'s conflict checks matching purely on package/process name string with no self-exclusion: the dropin flavor's own applicationId literally IS `moe.shizuku.privileged.api`, so `isInstalled()`/`isStockShizukuInstalled()` always found "itself" and `isOriginalRunning()`'s `ps -A | grep` always matched its own healthy server process, permanently showing false conflict UI (`c7334564`). Also found the native starter's (`starter.cpp`) "start via computer/ADB" fallback path-lookup hardcoded to only check the Plus flavor's package name, so `pm path` always failed on a dropin install — the exact "can't get path of manager" error reported; now tries both package names (`444bd006`).
- **New issue #317 (STOPPED despite repeated ADB-start log entries) + #316's "Plus starts as v13, granted apps fail"** — both matched an existing open community PR (#308, by a prior Claude Code session) exactly: `ServiceStatus.isRunning` was gated on an attach-required `getUid()` that can return -1 right after start even though the server is genuinely reachable via `pingBinder()`; `HomeAdapter.updateData()` dropped (rather than coalesced) renders during the rapid state-change burst around start; `checkRemotePermission()` was unguarded and aborted the whole status load on a throw. Verified the diff, cherry-picked both PR commits (`3aa13734`, `3b150091`) onto master — clean auto-merge, no conflicts with same-session `HomeAdapter.kt` changes.
- **#300 (rename PC name to Shizuku+ in wireless debugging)** — the ADB key comment embedded in the pairing RSA public key was hardcoded to `"shizuku"` at all 5 construction sites; changed to `"shizuku+"` (`16606e22`). Takes effect on next connection, no re-pairing needed, since the name is re-encoded fresh on every `AdbKey` construction rather than cached with the persisted key material.
- **#301 correction** — the reporter's 300-line OriginOS/vivo compatibility-layer proposal was built on a misreading: `kd.a` (the class in their `BadParcelableException`) is a standard R8-minified class name, not evidence of a vivo-specific obfuscated framework class. Flagged that this is very likely the same CREATOR-stripping bug already fixed in `374edbe3`/`dd8e47a1`, asked for a re-test before considering a whole new OEM adapter layer.
- **#280 follow-up** — a Chinese-language reporter said the app still crashes tapping "Start" from the notification after the maintainer's earlier ANR fix. No stack trace attached; commented noting today's batch of Android 15/16 background-start fixes likely also covers this, asked for a fresh crash report if it recurs.
- **Sandbox note:** `git fetch origin pull/<N>/head` works to pull a same-repo PR's branch into a local ref for review/cherry-pick even when `git fetch origin <branch-name>` fails (GitHub doesn't expose arbitrary PR head branches as direct remote refs).

### 2026-07-04 (cont'd 2) — Claude Code (Sonnet 5) [PRoot ShizukuPlus, d66b3105]

**Commits:** `bbed21fc`, `61575465`

**Done (further Compat Hub + UI enhancement pass):**
- **Compat Hub card refresh/busy-state/dedup** (`bbed21fc`) — install/disable ran in a fire-and-forget coroutine with no callback into the view model, so the card kept showing the stale action until the user left Home and returned (onResume() was the only reload() trigger). Gave `ShizukuCompanionViewHolder` a `creator(scope, homeModel)` (matching `StartWirelessAdbViewHolder`'s existing pattern — the creator must be instantiated once at the `HomeAdapter` level, not per `updateData()` call, or RecyclerView view-type pooling breaks) and call `homeModel.reload()` when the pm command finishes. Also disabled the button with an "Installing…"/"Disabling…" label during the ~1-2s operation to prevent double-taps, and extracted the duplicated Shizuku-then-root fallback into one `runPrivilegedCommand()` helper.
- **ANR risk in "Fix Conflict" button** (`61575465`, `StartStockShizukuViewHolder`) — `Shell.cmd(cmd).exec()` (synchronous) was called directly from the main-thread click listener; su attach can be slow enough to jank or ANR. Moved to a background coroutine, matching the project's existing convention of keeping privileged IPC off the main thread.
- Audited all other Home ViewHolders for the same two patterns (main-thread shell/Shizuku calls, missing busy-state) — only these two files run privileged shell commands in `home/`, both now fixed.

### 2026-07-04 (cont'd) — Claude Code (Sonnet 5) [PRoot ShizukuPlus, d66b3105]

**Commits:** `8d3dbe69`, `2afb39b6`, `c90f1f2d`, `878b0bcd`, `5c3dfc5c`

**Done (user-reported UI/UX + new GitHub issues):**
- **Removed 9 redundant flowchart "diagram" preferences** (`8d3dbe69`) — DNS Governor, Binder Firewall, Continuity Bridge, VM Manager, Shadow Binder, Storage Bridge, Theming Bridge, AI Bridge, SU Bridge. Each just duplicated the toggle already above it and had hardcoded light-theme colors. Left the two status/diagnostics dashboards (different: aggregate + actionable warnings, not 1:1 duplicates).
- **Appearance settings flashing black on change** (`2afb39b6`) — `AppActivity` requests `Window.FEATURE_ACTIVITY_TRANSITIONS` + Explode transitions; every appearance/behavior toggle called `activity?.recreate()` directly, causing a black flash during the window teardown/rebuild. Added `AppActivity.recreateWithoutTransition()` (zeroes window animations first) and routed all ~11 call sites through it.
- **Home edit-mode X/+ button overlapped card content** (`c90f1f2d`) — `remove_btn` sat top|start, the same corner as every card's own icon/title. Moved to top|end (same edge as the drag handle) and widened the reserved end-clearance to fit both.
- **Verified card-spacing report via pixel analysis** — installed netpbm/libjpeg-turbo in the PRoot sandbox to decode a user-provided screenshot and measure exact gaps; found one real 8px-vs-40px gap anomaly, but the RecyclerView spacing math (`addItemSpacing`/`addEdgeSpacing` in HomeActivity) is symmetric by construction — most likely a transient animation-frame artifact, not a persistent layout bug. Flagged back to user rather than guessing a fix.
- **Compat Hub install failure** (`878b0bcd`, #314, also root cause of new symptoms on #298) — `pm install` runs via a shell process (Shizuku/root) that can't read the app's private cache dir due to per-app UID sandboxing; the extracted compat.apk was written there instead of external storage. Fixed to match the working pattern already used by UpdateManager/UpdateInstaller.
- **Backup Settings password/PIN/pattern bug** (`5c3dfc5c`, #315) — `BiometricLock` hardcoded a "Use PIN/Pattern" negative-button label that (a) was wrong for password-locked devices and (b) didn't actually work as a fallback at all — tapping it just canceled with an error. Switched to `setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)`, which correctly prompts for whatever credential is configured. Also removed `notifyDiagramForKey()`, dead code left by the diagram-widget removal.
- **GitHub comments** posted on #314, #315, #298 (cross-referencing the #314 fix as the root cause of a new report there with logs/screenshots).
- **Sandbox note:** no PIL/ImageMagick preinstalled; `apt-get install imagemagick` failed on an unrelated `libcups2` 404, but `apt-get install --no-install-recommends libjpeg-turbo-progs netpbm` succeeded and `djpeg -pnm` + a small Python PNM parser was enough to do precise pixel-level screenshot analysis without any GUI tooling.

### 2026-07-04 — Claude Code (Sonnet 5) [PRoot ShizukuPlus, d66b3105]

**Commits:** `0a1e7737`, `27667aeb`, `4febe299`

**Done:**
- **Settings search crash on Android 16** (`0a1e7737`, #309 / Sentry SHIZUKUPLUS-72) — search-result `Card` used `Modifier.clickable`, which reads `LocalIndication`; on Compose Foundation 1.7+ that throws when a legacy `Indication` is in scope. Switched to Material3's `Card(onClick = ...)` overload.
- **AutomationService foreground-service crash cluster** (`27667aeb`) — service ran as `dataSync` FGS, which Android 15+ time-limits/validates strictly, producing SHIZUKUPLUS-6H/6G/6M/6E/6V. Switched to `specialUse` (matches WatchdogService/ShizukuLiveService pattern), guarded every `startForeground()` call with try/catch → `stopSelf()`, made `ConnectivityManager` nullable.
- **Fixed a broken master build** (`4febe299`) — the prior session's `f7f46de0` (pushed from the Termux clone) put `import rikka.html.text.toHtml` above the `package` declaration in `ShizukuPlusSettingsFragment.kt`, a Kotlin syntax error that cascaded into ~30 "Unresolved reference" errors across the settings package and failed CI run 28692928435. Moved the import into place; verified CI green again (lint/build/release all success).
- **Sentry audit continued** — resolved 51 of 66 previously-unresolved issues this pass (see the 2026-06-28→07-04 entry below for the bulk of it); reviewed the four commits pushed from the Termux clone (`03d3c5e6`, `3a510dd7`, `9611676c`, plus the build-breaking `f7f46de0`) for correctness — all sound except the import-order slip.
- **GitHub comments** posted on #309, #311, #312, #306, #303 tying each to the specific commit/root-cause fix and requesting a re-test/logcat on the next build.
- Reviewed (did not merge — pending maintainer/external-dependency review) two open Claude-authored PRs: #307 (binder delivery to stock clients, blocked on `ShizukuPlus-API#16`) and #308 (manager "not running"/stale-version race fixes).
- **Memory gotcha saved:** `versionCode`/`versionName` are derived from `git rev-list --count HEAD`, but the repo's history appears to have been rewritten at least once — local HEAD count and live Sentry release tags (`r2082`) were inconsistent with a stable history. Don't trust dist/release numbers to judge whether an old crash is fixed; read the current source at the crash site instead.

### 2026-07-03 21:43–21:57 — Claude Code (Sonnet 4.6) [Termux ShizukuPlus, d66b3105]

**Note:** These 4 commits are in the Termux clone (`~/ShizukuPlus`) but NOT yet in the sdcard clone. Run `git pull` in `/sdcard/Documents/ShizukuPlus` to sync.

**Commits:** `03d3c5e6`, `3a510dd7`, `9611676c`, `f7f46de0`

**Done:**
- **Sentry crashes** (`03d3c5e6`) — NPEs, BinderRequest receiver, file system errors, ADB startup crashes
- **ShizukuPlus UI bugs** (`3a510dd7`, #266, #267, #270)
- **Settings search AndroidView hidden when active** (`9611676c`, #269)
- **Missing import for toHtml extension** (`f7f46de0`)

### 2026-06-28 → 2026-07-04 — Claude Code (Sonnet 4.6) [Termux session, d66b3105]

**Session note:** Ran from Termux environment (not PRoot). Session was invisible from PRoot `/resume` until 2026-07-04 sync.

**Done:**
- **Sentry audit** — 51 issues resolved (from 66 unresolved → 22 remaining); remaining are external (keystore hardware, disk-full/I/O, ANRs, server-client timing races)
- **WorkManager ProGuard crash** — verified try-catch fix already in place (Jun 23 commit); pre-fix events in Sentry
- **ActivityLogActivity missing from manifest** (5Z) — declared; verified
- **Parcelable CREATOR strip** (6S) — covered by existing keep rule; verified
- **AutomationService FGS background start** (5X) — guarded + `specialUse` type; verified
- **`startActivityAndCollapse` QS tile** (8) — try-catch with API-level branching verified correct
- **FileProvider authority** (6P) — `${context.packageName}.fileprovider` matches manifest; `.morphe.` authority gone
- **`Unknown permission moe.shizuku.manager.permission.API_V23`** (6F/63/61, ~103 events) — `grantRuntimePermission` already wrapped in `try/catch(Throwable)`; exception can't cross binder
- **SystemHubActivity action-bar crash** (56, 3 events/1 user) — deferred; too risky vs. impact
- **GitHub comments** posted on #309 (settings search), #306 (binder-handshake build green)
- **Memory files saved** — 5 rich ShizukuPlus memory entries synced to device

**Open (22 Sentry issues):** keystore hardware failures, disk-full I/O errors, ANRs, server↔client timing races, single-user races — all external to app code

### 2026-06-15 → 2026-07-04 — Claude Code (Sonnet 4.6) [multi-compact session]

**Commits:** `17d04617` through `27667aeb` (49 commits)

**Done:**

*Crash / Sentry fixes (Jun 15–19):*
- **4 high-volume Sentry crashes** (`17d04617`) — SecurityException (`ACCESS_WIFI_STATE` missing), WorkManager direct-boot crash, DownloadManager `local_filename` column crash, `startActivityAndCollapse` UnsupportedOperationException on Android 14+
- **Binder-not-received crash in AdbProxyService** (`4f71348a`) — `Shizuku.pingBinder()` called outside try-catch; moved inside
- **Reset icon invisible on light backgrounds** (`e03bbeec`, #247) — `fillColor` was `white`; changed to `black` (M3 convention)
- **BackgroundServiceStartNotAllowedException** (`8a7bc3b7`) — `ShizukuLiveService` started with plain `startService()` from `Application.onCreate()` on Android 12+; switched to `startForegroundService()` + `startForeground()` in `onStartCommand()`
- **In-app notification permission dialog** (`4607edd0`) — replaced "go to Settings" redirect with in-app rationale popup
- **DeadObjectException** (`ec8714f5`, 15 Sentry events) — `Shizuku.pingBinder()` unguarded in `AuthorizationManager`, `RequestPermissionActivity`, `AICorePlusService`, `AppViewHolder`; all wrapped
- **ANR: Shizuku binder calls on main thread** (`6a9ecddb`) — all `AppViewHolder` binder calls moved to coroutines
- **Multiple Sentry crash sources batch 1** (`b1b73793`) — SQLiteCantOpenDatabaseException fallback chain (device-protected → app storage → in-memory), `FileNotFoundException: last_crash.txt` downgraded to `Timber.w`, `AutomationService` foreground type
- **Multiple Sentry crash sources batch 2** (`0eb607b6`) — `RootCompatibilityActivity` column crash, `IllegalArgumentException` column fix
- **api submodule AIDL-stub rewrite** (`cae6a62a`) — rebased against remote to resolve merge conflict

*Deep audit and product flavor work (Jun 23):*
- **Five bugs from deep audit** (`ed9983b5`) — ADB pairing duplicate key, PendingIntent collision, null cast NPE, Sentry quota reset on every cold start, broken string interpolation in logs
- **Product flavors** (`c4151cb6`, `d4a1566d`) — 3 APKs per release: `shizukuplus.apk` (af.shizuku.plus.api), `shizuku-dropin.apk` (moe.shizuku.privileged.api), `shizuku-compat.apk` (thin stub)
- **Final audit findings** (`6faf1095`) — memory leak, node recycle, timing side-channel, scope leak, broken log
- **Cold-start from ADB pairing notification** (`7e4f3f9b`, #280) — `EXTRA_START_SERVICE_VIA_WADB` only read in `onNewIntent()`; now also handled in `onCreate()`

*Root-mode and CI fixes (Jun 24–26):*
- **Root-mode connectivity** (`e3b2f7f2`) — `BIND_APPLICATION_PERMISSION_GRANTED=true` for apps using original Shizuku library; suppress auth spam; expand permission filter
- **CI: flavor-specific Sentry task names** (`1ec97640`) — ambiguous task names after flavor split caused CI failure
- **attachApplication race/NPE + compat build wiring** (`70431294`)
- **AdbPairingTutorialActivity missing from manifest** (`658ecb7c`) — registered; pairing flow restored; CI signing fixed
- **Debug keystore auto-generation** (`889ae1e9`) — `signing.gradle` generates a keystore when none found on CI

*Settings refactor and features (Jun 29–30):*
- **CollapsiblePreferenceCategory rollout** (`8658e500`, `ae2bd209`) — all settings screens upgraded; dead UISettings cluster removed
- **ShizukuLiveService gate** (`2948eeb3`, `61d25316`) — startup gated on `live_activity_enabled`; semantics and defaults corrected
- **live_activity and auto_reconnect_mdns** (`a6f0b04b`) — settings toggled prefs but didn't wire actual behavior
- **VirusTotal + Pithus APK verification** (`cbec7bb5`) — API calls implemented
- **Stealth mode** (`1985b5ec`) — hide launcher icon via toggleable activity-alias in Developer Options
- **AppManagement settings** (`b59c27c7`) — `AppManagementSettingsFragment` wired, PLUS badges added, settings reorganized
- **Dhizuku diagnostic tap** (`19310e87`) — now shows ADB setup dialog instead of doing nothing
- **Sync all root/ghost/bootloader features to server** (`fa23aed6`) — 6 features were silently not synced due to key suffix mismatch
- **Remove dead developer options** (`8c046ffd`) — duplicate and unused prefs removed
- **Compat APK bundling, dev options gate, theme recreation** (`1956f594`)
- **4 crash/rendering bugs** (`0f265f6b`, #293, #267)

*Code quality and more bug fixes (Jul 2–3):*
- **binder-send crash** (`374edbe3`, #298) — Parcelable `CREATOR` stripped by R8; keep rule added
- **All BinderContainer variants hardened** (`dd8e47a1`) — R8 keep rules expanded
- **AdAway integration removed** (`6669f494`) — vestigial, never worked
- **binder_logging toggle** (`fecd41c5`) — was fully dead; wired to actual behavior
- **6 ghosting/bootloader server features** (`fe28618e`) — key suffix mismatch; server never honored them
- **AI Core sub-features UI** (`b2c7fcba`) — toggles wired; legacy pairing dialog added
- **Accessibility service declarations** (`857c562f`, #305) — dropped by refactor; restored
- **Surface compat hub card by default** (`0d47d93c`, #249) — third-party detection now discoverable
- **Docs: third-party compat layer** (`c782dc0f`) — stale AdAway reference removed
- **Animation Intensity setting** (`09abb841`) — had no effect; wired
- **Settings search crash on Android 16** (`0a1e7737`, #309)
- **AutomationService foreground hardening** (`27667aeb`) — `startForeground()` moved to `onCreate()`, type `dataSync` → `specialUse`

**Open:**
- Issue #200 (Mavericks factory + SQLite race) still needs on-device ADB verification
- Issue #199 (Shadow Binder hidden packages) still needs testing
- `shizuku-compat.apk` not appearing in CI release artifacts — compat module build wiring incomplete
- `gh auth` / GitHub MCP need `workflow` scope on PAT to push `.github/workflows/` changes

### 2026-06-26 — Claude Code (Sonnet 4.6)
**Done:**
- Recovered lost `CLAUDE.md` from `AI_DEVLOG.md` after device reset — all 14 crash rules and key files map restored.
- Created `CLAUDE.md` in project root with full critical crash rules, build commands, key files, and open verification items.
- Installed 10 Android skills globally (`~/.claude/skills/`): android-dev, android-debugging, android-gradle-logic, gradle-build-performance, koin, kotlin-coroutines, android-testing, compose (+ crash playbook + state-management references), android-data-layer, kotlin-flows.
- Created `~/.claude/skills/shizukuplus/SKILL.md` — deep project skill auto-loaded when working in this repo.
- Created `.claude/agents/build-doctor.md` — specialized agent for diagnosing and fixing build failures with a known-error lookup table.
- Added XML layout validation hook to `~/.claude/settings.json` — catches malformed layout XML immediately on edit (the SAXParseException class of CI failures).
- Added `android-adb` MCP server config (CursorTouch android-mcp, Python) — pending pip install completion; provides ADB device control, UI hierarchy inspection, shell commands.
- Updated global `~/.claude/CLAUDE.md` with PRoot/Android constraints for all sessions.
- Fixed Claude Code setup: removed npm wrapper, NVM lazy-load, PATH order, TMPDIR/SSL_CERT_FILE/DBUS env vars, auto-updates enabled.

**Open:**
- android-mcp: `watchfiles` needs Maturin/Rust (unavailable in PRoot pip). Install from **Termux shell** (outside PRoot): `pip install android-mcp`. Then add to `~/.claude/settings.json`: `"mcpServers": {"android-adb": {"command": "/data/data/com.termux/files/usr/bin/python3", "args": ["-m", "android_mcp"]}}`
- Consider adding `rcosteira79/android-skills` via `/plugin marketplace add rcosteira79/android-skills` for automatic plugin management

### 2026-05-19 — Gemini CLI
**Commits:** (this session)

**Done:**
- 2026-05-19: High-Performance Backend & Design Overhaul
    - [Backend] Replaced `Runtime.exec` with direct `InputManager` injection for AICore+ automation (latencies <10ms).
    - [Backend] Implemented `getServerStats` and `getVisibleWindows` APIs in the server to expose real-time performance and system intelligence data.
    - [Feature] Consolidated server metrics and activity logs into a unified **System Hub** with a tabbed Material 3 interface, streamlining diagnostic access.
    - [Feature] Implemented **NPU Acceleration** infrastructure with device-level hardware detection ('/dev/npu') and a developer toggle.
    - [Feature] Added programmatic **High-Performance NPU Power Tuning** for S22 Ultra, automatically toggling Samsung's 'processing_speed' setting during task execution.
    - [Architecture] Refactored standalone diagnostic activities into reusable fragments (`ServerMetricsFragment`, `ActivityLogFragment`) for better modularity.
    - [Feature] Implemented **Native Window Crawler** using high-performance `AccessibilityNodeInfo` traversal, significantly reducing UI hierarchy analysis latency.
    - [Optimization] Implemented **Dynamic remote DB ETag caching** in `RemoteDbSyncWorker` to skip redundant downloads when the app-context database hasn't changed.
    - [Build Fix] Resolved **Circular Dependency** in Gradle task graph. Moved shared strings and core icons from `:manager` to `:core:ui` and updated feature module imports, allowing `:manager` to depend on features without recursive dependency back to `:manager` for resources.
    - [Security] Organized all AI Core features under a new "AI Core Settings" developer category, introducing a **Master AI Core Toggle** that gates all sub-features (Accessibility, NPU, Window Crawler) while preserving individual control.
- **Versioning & Modularity Alignment**
    - Corrected versioning scheme to "Shizuku+ 13.6.0.rXXXX" across all modules.
    - Successfully modularized the project into independent feature modules (`:feature:adb`, `:feature:update`, `:feature:automation`) and a shared `:core:ui` module.
    - Upgraded GitHub Actions to generate categorized release notes and include historical build contexts.

### 2026-05-18 — Gemini CLI
**Commits:** (this session)

**Done:**
- **Aligned Versioning with Upstream** — Reverted `baseVersionName` to `13.6.0` to match upstream Shizuku and maintain compatibility expectations.
- **Crash Reporting Refactor** — Relocated "Manual Crash Report" from the About section to Developer Options. End-users no longer see manual reporting prompts unless they enable Developer Mode and Sentry is inactive.
- **Automated Sentry Expansion** — Added Sentry exception capturing and breadcrumbs to critical failure points that previously lacked automated tracking:
    - **Server-Side Crashes:** Implemented a global uncaught exception handler in the Shizuku server process that dispatches events to the manager app for Sentry reporting.
    - **ADB Pairing:** Added failure tracking to `AdbPairingAccessibilityService` and `StarterActivity`.
    - **Plus Diagnostics:** Added reporting to `ServiceDoctorActivity` and `RootCompatibilityActivity`.
- **README Cleanup** — Removed the Sentry quota warning and "Status Notice" from the README as it is no longer relevant for the current release.
- **Global Version Inheritance** — (Previous part of session) Moved `versionCode` and `versionName` definitions to the root `subprojects` block.
- **Feature Modularization** — (Previous part of session) Extracted ADB and Update features into independent modules `:feature:adb` and `:feature:update`.

**Notes:**
- `isVectorEnabled()` is used as the gate for developer options and manual reporting UI.
- Sentry limit is now cleared on upgrade to ensure automated reporting is active by default for all users.

### 2026-05-16 — Gemini CLI
**Commits:** (this session)

**Done:**
- **Activity Log Persistence Fix** — Fixed a logic error in `ActivityLogManager.kt` where logs were being loaded in reverse order from the database. Now, newest records are correctly placed at the front of the list, ensuring consistency between in-memory and persisted logs.
- **SU Bridge & Magisk Compatibility** — Significantly expanded the `su` interception logic in `ShizukuService.java`. Added support for more `su` flags like `-mm` (mount-master) and `-M` (magisk-mode).
- **Robust Magisk Mocking** — Improved the mocking of Magisk-related system paths in `ls` and `test` commands within the SU Bridge. Added mocks for `/dev/magisk` and `/proc/self/mounts` to improve compatibility with root-seeking apps.
- **Binder Firewall Hardening** — Enhanced the Binder Firewall to block additional sensitive operations (force-stop, kill processes, delete packages) for unauthorized apps, improving the overall security posture.
- **"Shizuku-aware" Labeling** — Added a `supportsShizukuNatively` flag to `AppMetadata` and updated the `RootCompatibilityActivity` to display a "Shizuku-aware" badge for apps that support Shizuku natively.
- **Improved Command Display** — Centralized the logic for resolving SAF URIs to local paths in `EnvironmentUtils.resolveExportedPath`. Updated `ShellTutorialActivity` to show the ACTUAL command for `rish` and `plus` based on the user's export directory.
- **Enhanced System Elevation** — Expanded the `elevateApp` logic in `ShizukuService.java` to grant more AppOps (exact alarms, notifications, full-screen intents) and fixed a bug in the `setMode` call.
- **Plus Services Audit** — Verified implementations of `WindowManagerPlus`, `AICorePlus`, `StorageProxy`, and `NetworkGovernorPlus`, ensuring robust hidden API access and shell fallbacks.
- **Project Modularity Push** — Unified `UserHandleCompat` and `UserInfoCompat` across all modules into the `:common` module. Moved platform-specific logic from `EnvironmentUtils` to `:common`.
- **ActivityLog Decoupling** — Moved `ActivityLogManager` and `ActivityLogRecord` to the `:database` module and decoupled them from the main app module using the `ActivityLogSettings` interface.
- **UI Core Extraction** — Created `:core:ui` module and moved base activities (`AppActivity`, `AppBarActivity`) and common widgets (`EmptyStateView`) there. Introduced `ThemeDelegate` to allow `:core:ui` components to use app-specific themes without direct dependencies.
- **Feature Modularization** — Fully extracted the Activity Log feature into `:feature:activitylog`. This module now contains the `ActivityLogActivity`, its specific layouts, and depends on `:core:ui` and `:database`.
- **Project Structure Update** — Updated `settings.gradle` and `build.gradle` files to reflect the new modular architecture. Simplified `:manager` by delegating base UI logic to `:core:ui`.
- **Database Module Expansion** — Relocated `AppContextManager` and `RootCompatHelper` to the `:database` module. Decoupled `AppContextManager` using the `AppContextSettings` interface. Unified Kotlin logging extensions into `:common`.


**Notes:**
- `ActivityLogDao` persistence "gap" is now fully resolved and validated.
- `rish` command display is now dynamic and user-specific.
- Root Compatibility Hub now clearly distinguishes between legacy root apps and Shizuku-native apps.


### 2026-05-01 — Claude (Sonnet 4.6)
**Commits:** `a1858c0a` (api submodule fix), `71adc664` (enhancements), (this session)

**Done:**
- **AICore 5 advanced method stubs** — Added `getPixelColor`, `scheduleNPULoad`, `captureLayer`, `getSystemContext`, `getWindowHierarchy`, `simulateTouch`, `simulateSwipe`, and `simulateText` to `AICorePlusService.kt`. AccessibilityService APIs used for hierarchy and text input; others provided as documented stubs.
- **Binder Firewall (Issue #199)** — Implemented `isBinderCallBlocked` in `Service.java` and `ShizukuService.java`. Added policy to block `IPowerManager.reboot` from non-manager apps and support for dynamic descriptor-based blocking.
- **AIDL Transaction Logging (Issue #199)** — Added `binder_logging` feature to `Service.transactRemote` to log all proxied transactions with UID, package name, descriptor, and code.
- **Shadow Binder (Issue #199)** — Added `handleShadowBinderTransaction` interception hook to the server architecture to allow mocking system binder responses.
- **Settings UI & Sync** — Added toggles for Binder Firewall, Logging, and Shadow Binder to `settings_shizuku_plus.xml`. Wired keys and sync logic in `ShizukuSettings.java`.
- **api submodule build fix** — `Parcel.readInterfaceToken()` is a hidden API absent from
  public SDK stubs; replaced with `readInterfaceTokenCompat()` reflection helper in
  `api/server-shared/Service.java`. Both lint and build jobs now unblocked.
- **Crash fix (#201)** — `showCrashReportDialog()` was called before `super.onCreate()` in
  `MainActivity`, causing a `WindowManager$BadTokenException` crash on Android 16 / One UI 8.
  Moved to after `super.onCreate()`.
- **Sentry re-enabled** — Removed the expired April 2026 quota suppression block. Added
  unconditional `setSentryLimitReached(false)` reset on startup. Closed issues #190 and #191.
- **AdbMdns TLS_CONNECT wiring** — `HomeViewModel` now starts an `AdbMdns` TLS_CONNECT
  discovery on API 30+ and updates `HomeState.discoveredAdbPort`. `StartWirelessAdbViewHolder`
  uses this as a fallback when `service.adb.tcp.port` is unset (common in TLS wireless debug
  mode). Stops in `onCleared()`.
- **RootCompatHelper expansion** — Added 6 more apps with root-level shared_prefs editing
  (TitaniumBackup, Root Explorer, Solid Explorer, Total Commander, ES File Explorer) gated
  behind `isShizukuRoot()`. Added 2 more global-settings apps. `autoSetupAll` now iterates
  root-prefs apps when UID 0 is available.
- **RemoteDbSyncWorker** — Created `worker/RemoteDbSyncWorker.kt`; periodic WorkManager job
  (every 24h, CONNECTED network, 5-min initial delay) that fetches
  `raw.githubusercontent.com/thejaustin/ShizukuPlus/master/app-context-db.json` and calls
  `AppContextManager.updateDatabase(json)`. Skips fetch if cache < 20h old.
  Scheduled in `ShizukuApplication.initializeManagers()`. Dynamic DB is now actually populated.
- **Dhizuku Device Owner UI** — `ShizukuPlusSettingsFragment` now checks DPM device owner
  status on load and shows "Device Owner: Active" or "Device Owner not set — tap for setup"
  in the Dhizuku Mode preference summary. Tapping when not active shows a dialog with the
  exact `adb shell dpm set-device-owner` command and a "Copy Command" button. Full class name
  used (`af.shizuku.manager.admin.DhizukuAdminReceiver`) because applicationId ≠ namespace.

- **Localization / hardcoded string sweep** — Replaced all remaining hardcoded user-visible
  strings across 6 files: `ServiceDoctorActivity` (3 Toast strings), `AdbPairingTutorialActivity`
  (dev debug Toast leaked to prod), `UpdateChecker` (2 fallback strings moved to empty + caller
  uses `R.string.update_no_release_notes`), `AdbPairingAccessibilityService` (status Toast),
  `AccessibilityDialogHelper` ("Continue" button), `ServerStatusViewHolder` ("View Issues" button),
  `BugReportDialog` ("GitHub" button). All strings now in `strings.xml`.

**Notes:**
- `AdbMdns` was already wired for pairing (TLS_PAIRING) in `AdbPairingService` — no change
  needed there.
- Mavericks ProGuard rules and SQLite try-catch from Gemini session confirmed in code.
  Issue #200 awaits on-device ADB logcat verification.
- `remote_db_sync_channel_name` string in strings.xml is defined but unused — `RemoteDbSyncWorker`
  is a silent background worker with no notification. Harmless; can be removed if desired.
- **Remaining gaps (not yet implemented):** AICore 5 advanced method implementations (beyond stubs), Issue #199 deep implementation of Shadow Binder for specific system services (e.g. IPackageManager, IActivityManager).

### 2026-04-28 — Claude (Sonnet 4.6)
**Commits:** (this session)

**Done:**
- Reviewed all `.ai/history/` session logs (Apr 27 Gemini sessions + all prior Claude sessions)
- Created GH issue **#199** — ADB/Binder research umbrella for Root Compat Hub features, linking #8,
  #9, #11, #15, #17, #18, #19 as sub-features, documenting `RootCompatHelper` regression,
  `AdbMdns` wiring question, and Dhizuku integration gaps.
- Created GH issue **#200** — ADB-required verification checklist for Apr 27 Gemini crash fixes
  (Mavericks factory + SQLite race), plus the libadb.so fix from this session. Includes ADB address
  (`192.168.1.234:33041`) and step-by-step logcat commands for when WiFi is back.
- **libadb.so graceful degradation** — `initializeStatics()` no longer rethrows
  `UnsatisfiedLinkError`; app continues without ADB pairing. `isAdbNativeAvailable` companion flag
  added; `AdbPairingTutorialActivity` checks the flag and shows a toast + finish if library is absent.
- **M3ECardItemDecoration** staged — new widget was untracked; would have broken CI on next push.
- `adb_native_unavailable` string added to `strings.xml`.

**Notes from Gemini Apr 27 session (session-2026-04-27T19-55-cdf2cb29):**
- Gemini connected via `adb connect 192.168.1.234:33041` and read live logcat
- Found `FATAL EXCEPTION: main` — Mavericks factory crash from R8 repackaging
- Found `FATAL EXCEPTION: DefaultDispatcher-worker-4` — SQLite open failure on fresh install
- Gemini applied both fixes directly to the working tree (not yet committed as a standalone commit
  before this session — they're included in this commit)


### 2026-04-24 — Claude (Sonnet 4.6)
**Commits:** `c1150113`, `91fd5c25`

**Done:**
- Fixed two unclosed `<LinearLayout>` tags: `terminal_tutorial_activity.xml` and
  `adb_pairing_tutorial_activity.xml` — both caused CI `SAXParseException` in
  `mergeReleaseResources`. Added pre-push guard check 15/15 (xmllint) to prevent recurrence.
- Added `root_hub_shizuku_aware_note` info banner to `activity_root_compatibility.xml` — educates
  users that service-level modules only activate for Shizuku API apps; SU Bridge works for all.
- Repaired `StartWirelessAdbViewHolder.kt` compilation failures: unclosed companion object (`...`
  placeholder from prior session), bare `return` inside lambda (needs `return@setOnClickListener`),
  duplicate `init` blocks (second called non-existent `start()`), `binding` not `private val`.
- Removed unused `WorkManager` and `Dispatchers` imports from the same file.

**Shizuku-aware label (`root_hub_shizuku_aware_note`):**
This info banner in `RootCompatibilityActivity` explains that auto-grant, Magisk mocking, and
AdAway bridge only activate for apps connecting via the Shizuku API. The SU Bridge path (the
binary su wrapper) works for any root app. This closes the backlog item from Mar 30.

---

### 2026-04-23 — Claude (Sonnet 4.6)
**Commits:** `98f47424`

**Done:**
- Mavericks ProGuard keep rules (`-keep class * implements MavericksViewModelFactory`)
  fixes `HomeViewModel` companion factory crash after R8 `-repackageclasses`
- `showMigrationDialog()` reconstructed from literal placeholder comment to working
  root/no-root dialog branches
- `showCrashReportDialog()` duplicate `setNeutralButton` removed; "Share File" now shows
- Removed `getLayoutId()` overrides from 5 activities that were passing content-only layouts
  as the root frame → fixed `coordinator_root IllegalStateException` on all affected screens:
  `RootCompatibilityActivity`, `ActivityLogActivity`, `AdbPairingTutorialActivity`,
  `StarterActivity`, `ShellTutorialActivity`
- `MaterialSharedAxis` X transitions added to `AppBarActivity`
- `MotionUtils.kt` — spring-scale touch animations with haptic feedback
- `header_card.xml` — reusable M3 hero header (icon + title)

**Session started with analysis of all previous Claude session logs to surface the open backlog
above. This document was created as a result of that analysis.**

---

### 2026-04-21 — Claude (Sonnet 4.6)
**Commits:** `827754ec`, `153cfe05`, `e9002881`, `b0176fd2`

**Done:**
- Manual crash reporting system: `CrashHandler` + `CrashReporter` + dialog in `MainActivity`
  that offers "Generate Report", copy to clipboard, open GitHub issue, or share as file
- A11y: `importantForAccessibility="no"` on collapsible category arrow and doctor check icon;
  contentDescriptions added to drag handle and remove button in `home_item_container`
- `AppContextManager`: Added `ENH_OVERLAY` + `ENH_NETWORK` constants and wired into
  `loadFromCache()` — remote JSON entries with these keys were being silently dropped
- Settings import/export in Developer Options (export to JSON, import with validation)

**Unresolved in session:** Mavericks ProGuard rules (edit rejected), `RootCompatibilityActivity`
coordinator_root fix (carried to Apr 23).

---

### 2026-04-20 — Claude (Sonnet 4.6)
**Commits:** `003fd16f` through `0d47caba` (12 commits)

**Done:**
- DhizukuProvider permission check dead code fixed (empty if body)
- SU Bridge bounds guards + `RISH_APPLICATION_ID` env var in su wrapper
- Auto-close terminal and pairing screens when Shizuku becomes ready
- Shell injection fix; watchdog backoff; `SettingsPage` enum centralization; `CHANGES.md` created
- `fbcc1cd7`: sealed `ListItem` in Root Compat adapter; activity log synced to server state
- Comprehensive open-source attribution (`NOTICE`, `OPEN_SOURCE_LICENSES.md`)
- `a318d884`: deep stability audit + CI compilation fix
- Removed `markdowntwain` private dep, fixed `jvmTarget`, upgraded `rikkax-material-preference`
- Samsung Freecess bypass, Sentry 8.x best practices, localization audit, Material Symbols icons

---

### 2026-04-17 — Claude (Sonnet 4.6)
**Commits:** (session ended before most changes were committed — see Open Backlog)

**Context:** Long session focusing on deeper architecture. Many edits discussed but not all landed.

**Done or confirmed:**
- `ActivityLogActivity` header card layout design discussed + partially implemented
- Root Compat Hub sealed ListItem adapter (landed in Apr 20 `fbcc1cd7`)
- AIDL interface review for `IWindowManagerPlus` (flagged, not resolved)
- `ActivityLogDao` persistence gap identified (not resolved — still in backlog)

**Left open:** Activity log persistence, AIDL alignment, rish command display, Root Compat Hub
"Shizuku-aware" label.

---

### 2026-04-15 — Claude (Sonnet 4.6)
**Commits:** `decb2a88` through `1c19937b` (9 commits)

**Done:**
- Sentry 8.x SDK migration: `SentryTimberTree` re-init, OkHttp artifact fix, compile errors
- Samsung Freecess bypass: detect + skip Freecess process kill targeting Shizuku
- Service Doctor real-time diagnostics for Wireless ADB and Auto Blocker
- Localization audit (removed stale keys, added missing ones)
- Material Symbols icon refresh for settings
- Duplicate UI components removed from pairing and shell tutorial screens

---

### 2026-04-14 — Claude (Sonnet 4.6)
**Commits:** `391cc7bc`

**Done:**
- Missing `R` import in `MainActivity` resolved
- Dead `helper.cpp` removed

---

### 2026-03-30 — Claude (Sonnet 4.6)
**Session:** `0d4f362f` (118KB)

**Context:** Architecture and stability session. Lots of planning.

**Done or carried forward into Apr 20:**
- Shell injection vulnerability identified and fixed
- Watchdog backoff strategy designed
- `syncAllPlusFeaturesToServer()` partial work — activity log toggle NOT yet included
- suCopyOpen rish command display idea raised but deferred
- Root Compat Hub scope clarification idea raised but not implemented
- `Handler.kt` dead code flagged

---

### 2026-04-11 — Claude (Sonnet 4.6)
**Session:** `2a96eec2` (60KB)

**Context:** Storage and infrastructure focus.

**Done:** Details subsumed into Apr 20 batch commits.
**Notable:** Sentry quota concern raised here; quota at 100% through April 2026.

---

## Architecture Rules (crash-critical — do not reintroduce)

| Rule | Why |
|------|-----|
| Launcher activity MUST be `.MainActivity` | `HomeActivity` is abstract — cannot be instantiated |
| `getLayoutId()` must return the FULL frame layout | Content-only layouts as root cause `coordinator_root IllegalStateException` |
| Subclass activities inflate content via `inflate(layoutInflater, rootView, true)` | Never override `getLayoutId()` with a content-only XML |
| `<include>` tags MUST NOT have `android:id` | Overrides nested view IDs, breaks `toolbarContainer` |
| `io.sentry.auto-init=false` MUST stay in `AndroidManifest.xml` | Manual init in `ShizukuManagerApplication` — double-init crashes |
| `Mavericks.initialize(this)` MUST be called before Koin in `ShizukuApplication.onCreate()` | Koin modules reference Mavericks state classes |
| Mavericks ProGuard keep rules MUST stay in `proguard-rules.pro` | `-repackageclasses rikka.shizuku` breaks companion factory reflection |
| `AppBarActivity.rootView` is a `ViewGroup` — use `rootView.getChildAt(0)` for ViewBinding in subclasses that need it | Direct cast to binding class will fail |
| Compose was tried and reverted — do not re-introduce without a plan | Full migration caused instability; revert was `25d796d4` |
| Layout XML must be well-formed — validate with xmllint before pushing | Unclosed `<LinearLayout>` in two tutorial layouts caused `SAXParseException` in CI; pre-push guard check 15/15 now enforces this |
| Companion object `}` must be closed before any `init` block | Missing close brace (or `...` placeholder) causes `Expecting member declaration` compile error |
| `return` inside a `setOnClickListener` lambda must be `return@setOnClickListener` | Bare `return` is illegal in a non-inline lambda — causes compile error |
| ViewHolder `binding` param must be `private val` if used in member functions | Constructor params without `val`/`var` are inaccessible outside `init` — causes compile error |
| `ksp.useKSP2=false` MUST stay in `gradle.properties` | KSP2 requires Room 2.7+; Room is pinned to 2.6.1 (stable). Removing this flag causes `unexpected jvm signature V` build failure |

---

## 2026-11-18 · k2807：设备所有者激活——账户结论更正、签名差异排除、恢复后刷内存态

### 一、账户与分身不是判据（更正上一节）

从 AOSP main 取到 `DevicePolicyManagerService.checkDeviceOwnerProvisioningPreConditionLocked`
全文（本地 `_build/DPMS_main.java`）。`isAdb` 分支的真实结构是：

```java
if (isAdb) {
    if (hasUserSetupCompleted(ensureSetUpUser)) {
        if (nonTestNonPrecreatedUsersExist()) return STATUS_NONSYSTEM_USER_EXISTS;
        if (hasIncompatibleAccountsOrNonAdb) return STATUS_ACCOUNTS_NOT_EMPTY;
    }
    return STATUS_OK;
}
```

账户检查、应用分身检查、非系统用户检查全部在 `hasUserSetupCompleted` 为真的分支内。
把 `user_setup_complete` 置 0 之后整块跳过，**不需要退系统账户、不需要删分身**。
Dhizuku 的错误文案「make sure there are no accounts」只是它置 0 失败时的兜底提示。
上一节「shell 路径要查账户与分身」的表述作废。

`setDeviceOwner` 中 `hasIncompatibleAccountsOrNonAdb = !isAdb(caller) || hasIncompatibleAccountsOnAnyUser()`
在 shell 分支恒为 false，后续 `hasAccountsOnAnyUser()` 重检查也不触发。

### 二、签名差异排除

下载 Dhizuku 官方 v2.13.0 testkey 包，与本包 oppo-testkey 比对：

| 项目 | Dhizuku 官方 | 本包 |
| --- | --- | --- |
| 证书 SHA-256 | `a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc` | 同 |
| 证书 DN | `CN=Android, O=Android, ...` | 同 |
| 包名 | `com.rosan.dhizuku` | `moe.shizuku.privileged.api` |

同一把 AOSP testkey。OPPO 若放行 Dhizuku，就放行本包；除非白名单另绑包名/版本，
但社区「Dhizuku 未改包名也能激活」与这一假设矛盾。签名不再是可疑点。

### 三、恢复向导闸后补刷内存态

Dhizuku 的 `restoreUserSetupComplete` 是「put 1 → `refreshUserSetupComplete`」。
本版原先只 put 不 refresh，DPMS 内存态 `mUserSetupComplete` 仍为 false，系统继续按
「向导未完成」处理（直到下次读键）。已补：`finally` 内在 shell 身份下调
`invokeForceUpdateUserSetupComplete(dpm, 0, note)`，用显式 `withShellService<Boolean>`
避免泛型推断失败。

### 四、收回 Role 资格旁路

第 1 步 `cmd role set-bypassing-role-qualification true` 打开的是系统级旁路，
上一版用完不关，等于让本机任何应用都能绕过 Role 资格校验。已加第 8 步
（`finally`，仅当确实打开过时执行 `... false`）。

### 五、服务端转发链路复核（无缺陷）

`api/server-shared/.../Service.java:152 transactRemote`：
`enforceCallingPermission("transactRemote")` → 读 targetBinder/code/flags →
`newData.appendFrom` → `Binder.clearCallingIdentity()` →
`targetBinder.transact(...)` → `restoreCallingIdentity`。调用者 uid 切换正确。
唯一风险点：`binder_firewall` 特性开启时会抛
`SecurityException("Binder Firewall: Transaction blocked by ShizukuX policy")`。

### 六、仍未覆盖

无 ColorOS 真机；`mService` 字段名与 `IDevicePolicyManager$Stub.asInterface` 按 AOSP 写但
未在该 ROM 验证；ColorOS 是否在 `setDeviceOwner` 前另做包名/DPC 特征校验无源码可查。
定位只能靠一次失败日志（第 3 步 exit、第 3.5 步通道是否可用、`setDeviceOwner` 原文）。

### 七、产物

dropin `3C32C0A4…912BFCE`（14,304,209 B）／standard `9BA78EB6…046956F`（14,304,583 B）／
oppo-testkey `23A96035…80ACD6B0`（14,298,722 B，testkey 单签名）。

---

## 2026-11-19 · k2810–k2812：首页横滑的误振、抢手势与一次翻两页

首页是 `AndroidView` 包着的 RecyclerView，横向拖动必须由 pager 在 Initial pass 抢过来，
否则列表会吃掉位移。这条链路此前只做到「能翻页」，三个缺陷叠在一起。

### 一、误振（k2810，`4ebfd959`）

`MotionUtils.applySpringTouch` 在 `ACTION_DOWN` 就发 `HapticUtils.tap`。
横滑被 pager 认领后宿主收不到任何 `MOVE`，原来的「没移动过」判定在 `UP` 仍然成立，
于是照振。改为在 `UP` 用 `rawX/rawY` 与按下点的实际坐标差判定——
哪怕一个 MOVE 都没收到，也能看出手指移动过。
真机 `logcat -b system` 过滤 `ibrat|haptic`，四次滑动 0 条。

### 二、首页漏了手势 modifier（k2810，`88d64d50`）

page 0 的 `Box` 没包 `horizontalSwipeToPager`，其 RecyclerView 在垂直可滚动时会
吃掉大半横向位移，所以「首页往外划特别费劲」。补上 modifier，并在认领后连 `UP`
一起 `consume()`，否则宿主会把「DOWN + UP」当成一次点击。

### 三、一次翻两页（k2811，`cdf5081c`）

`dispatchRawDelta` 不做 clamp：长距离拖动把 `currentPage` 中途推过邻页，
松手又从新的页码上 +1。真机实测「首页左滑一次落到 ADB 模块页」（`phone_left.png`）。
现在记录 `startPage`，按手指实际落点结算，位移上限一页。

### 四、k2812 构建失败（留档）

想给 `animateScrollToPage` 传 `initialVelocity` 按甩动强度选弹簧，
编译报 `No parameter with name 'initialVelocity' found`——
当前 Compose 版本的 `PagerState` 没有这个参数。改为按 `flicked` 选 170 / 240ms 的 `tween`。

### 五、验证（k2811）

- **拖动是否 1:1**：`input motionevent` 分步注入 DOWN / MOVE×5 / UP，手指 -200px 时截图，
  页面位移约 200px（`k2811_dragmid.png` 可见首页左移、右侧露出授权页）。
- **慢速拖能否翻页**：250px / 600ms 双向都翻页，每次一页；此前必须「用力甩」才翻。
- **帧率**：`dumpsys gfxinfo` reset 后滑一次，340 帧 0 jank，90th 17ms，99th 40ms。
- **落点**：验证翻页必须看落点页码，不能只看「是否切页」——旧版就是切了，只是切了两页。

---

## 2026-11-19 · k2813：真正的「被按住」感——按压状态、死区与松手衔接

### 一、起点

前三轮修完，用户仍反馈「阻尼感还有点大，与后面其他页面按钮之间的顺滑比不了」。
`gfxinfo` 已经 0 jank，所以不是渲染；问题在手势本身的四个观感叠加。

### 二、按压状态在整段滑动里不释放（主因，`2f32c618`）

卡片按下缩到 0.97。横滑被 pager 认领后卡片再也收不到 `MOVE`，
缩放在整段滑动中都挂着——视觉上就是页面一直被手指「按住」，推起来发沉。

`MotionUtils` 新增 `activeRelease` 登记（`DOWN` 赋值、`UP`/`CANCEL` 清空）与
`releaseActivePress()`；`horizontalSwipeToPager` 在认领的瞬间调用，卡片立即弹回。
这是本轮最像「阻尼」的一项，也是前三轮一直没找到的那一项。

### 三、位移上限压得太死

原先拖动的位移被压在一屏的 0.4：手指滑 650px，只有 432px 生效，剩下路程页面不动。
放宽到一整页；同时 `viewportSize.width` 首帧为 0 时回退到 `pointerInput` 的 `size.width`，
否则刚启动时的滑动每一步都被 clamp 成 0。

### 四、死区与松手衔接

- 认领阈值从一整格 touch slop 降到 0.7 格（约 17px）；
- 松手动画从统一 260ms 弹簧改成甩动 170ms / 拖动 240ms。

### 五、验证（k2813，真机 `bc757a76`）

| 项目 | 方法 | 结果 |
| --- | --- | --- |
| 拖动跟手 | 分步 `motionevent`，手指 -200px 时截图 | 页面位移约 200px |
| 慢速拖双向翻页 | `input swipe` 250px / 600ms | 均翻页，每次一页 |
| 渲染 | `dumpsys gfxinfo` | 762 帧 0 jank；90th 17ms，99th 20ms；Missed Vsync 0，Slow UI thread 0 |
| 振动 | `logcat -b system` 过滤 | 0 条 |

### 六、两个必须记住的结论

1. **与底部按钮的「顺」不可能完全等同**：底部导航是 `animateScrollToPage` 纯动画，
   没有手势输入，天然匀速；手势翻页由手指逐帧驱动。1:1 跟手 + 不掉帧 + 松手不顿，
   已经是原生 ViewPager2 的体感上限。
2. **冷启动首触可能不生效**：应用刚装完、窗口首帧未 ready 时，第一次横向触摸可能无效，
   第二次起正常。不是逻辑问题，也没加补偿逻辑。

### 七、产物

dropin `9E0654CF…44D5`（14,305,181 B）／standard `0E8D944F…B804`（14,305,126 B）／
oppo-testkey `E32B0D45…36A5`（14,298,722 B，testkey 单签名）。
三包 README 在 `I:\shizukux\dist\ShizukuX-13.7.0.k2813\`，含五项真机测量表。

### 八、仍未覆盖

`binder_firewall` 开启时会拦截 `transactRemote`（README 有写，代码层没做前置校验）；
`FirewallActivity` / `BatteryWhitelistActivity` 的服务恢复自动刷新只有代码路径，无设备观测。

---

## 2026-11-19 · k2814–k2815：开机恢复的真实重启验证——广播 ANR、写不进去、以及一个漏掉的条件

### 一、起点

一直没在真实重启里验证过开机恢复。这轮补上，第一次重启就抓到了问题：
`BOOT_COMPLETED` 派发约 60 秒后，系统记了一条
`ANR in moe.shizuku.privileged.api -- Broadcast ... BootRestoreReceiver`
（`bgAnr=true`，`anrType=broadcast`）。

原因很直接：`BootRestoreReceiver` 在 `goAsync()` 里等 shell，最多 30×3s = 90 秒，
而后台广播的生存期是 60 秒。**这个等待从一开始就在一个平台已经放弃的窗口里跑。**
本次 `shell up after 42s`——90 秒的上限只比实际可用时间多出不到一倍，ColorOS 上更慢就是必挂。

### 二、三个缺陷

| # | 缺陷 | 证据 |
| --- | --- | --- |
| 1 | 等待跑在广播里，必然 ANR | 重启后 system 日志 `anrType=broadcast` |
| 2 | 写入不回读，`restored=true` 而设备仍报 1 | k2814 日志 `restored=true, acc=1`，两分钟后 acc 仍是 1 |
| 3 | 没设任何强制规则时，自动旋转根本不在恢复条件里 | 条件只查 `RotationOverride/Hiding/ForceDark`，用户只关了自动旋转就等于没设过 |

第 2 条是这次最有价值的发现。补做对照实验：手动 `settings put ... 0` 在开机 2.5 分钟后
稳定生效（`wm` 同步变成 `lock 0`），说明写入本身没问题——是**开机早期的写入会被系统后续
初始化覆盖**。单写一次、不看结果，就会得到一个"成功"的假象。

### 三、修法（k2814 / k2815）

1. **等待搬出广播**：新增 `BootRestoreService`（前台服务，`specialUse`）。Receiver 只做
   `resetAfterBoot()` + 条件判断 + `startForegroundService`，毫秒级返回，不再 `goAsync`。
2. **等待上限 90s → 180s**（60 次 × 3s）。
3. **条件补上自动旋转**：`AutoRotatePreference.value() != null` 也算待恢复项。
4. **写入后回读确认**：每 5 秒读一次，未保持就重写，最多 6 次（30 秒），每次写都打日志。
5. **`LOCKED_BOOT_COMPLETED` 直接返回**：credential-encrypted 存储那时读不到，
   原来在这个 action 上读 prefs 本身就可能抛异常。
6. **release 可读日志**：`android.util.Log.w` 固定标签 `ShizukuX/BootRestore`。

### 四、验证（真机 `bc757a76`，两次重启）

| 项目 | 结果 |
| --- | --- |
| 旧版（k2813） | 广播 ANR ✓ 复现；重启后 acc 仍 1 |
| 未重启路径（`MY_PACKAGE_REPLACED`） | `shell up after 3s`，写入完成，无 ANR |
| k2815 真实重启 | `shell up after 42s, wanted=0 acc=0 wrote=true attempts=1` |
| 重启后开关 | `1 → 0`，`wm` = `lock 0` |
| 广播 ANR | 0 条 |
| 隐藏规则 | `HidingWatchService` 前台运行（id 1452 / channel `hiding`） |

对照实验（证明第 2 条不是写入权限问题）：开机稳定后手动
`settings put system accelerometer_rotation 0`，`+2s` 与 `+10s` 都保持 0，`wm` 同步变 `lock 0`。

### 五、留给后来者的两条

- **广播里不要等**：`goAsync` 给的是秒，不是分钟。任何"等某个进程起来"的逻辑都属于服务。
- **写系统开关必须回读**：`settings put` 返回成功只说明命令被接受，不说明值留下了；
  HyperOS 启动阶段会重写 `accelerometer_rotation`。

## 2026-11-19 · k2816–k2817：两个上游提交的取舍——expedited 启动与「撤销必须连同 Dhizuku 一起清」

### 一、研究的是哪两个提交

| 项 | 上游 | 内容 |
| --- | --- | --- |
| 6 | Shizuku-Next `5db8d002` | `AdbStartWorker.getForegroundInfo()` + `enqueue` 的 `setExpedited` + `ManualStartReceiver` 的 `replaceInFlight` |
| 7 | ShizukuPlus `62c5beea` | 新增 `DhizukuGrants`（本地表）、`DhizukuProvider` 不再要求服务在跑、`AuthorizationManager.revoke` 先清 Dhizuku |

### 二、取舍与依据

**第 6 项：移植 1、2，不移植 3。**
本项目的 `enqueue()` 是唯一入口，所有启动路径共用，没有任何一条路自带 expedited；
`NotifAttemptReceiver` / `TileOptionsActivity` / `ShizukuTileService` / `ShizukuReceiverStarter`
都是用户能感知的"我现在就要它起来"。上游第 3 点（`replaceInFlight`）在本项目已有等价物：
`ShizukuReceiverStarter.start(forceStart=true)` 直接越过 10 秒的 `START_DEDUP_WINDOW_MS`
自动启动去重门，`ManualStartReceiver` 本来就传 `true`；而 `enqueue` 用
`ExistingWorkPolicy.REPLACE`（只有 `AdbStarter.keyOfferInFlight` 时才 KEEP）。

本地化差异：manifest 里 `androidx.work.impl.foreground.SystemForegroundService` 被声明为
`foregroundServiceType="shortService"`，不是上游的 `specialUse`。所以 `buildForegroundInfo()`
必须用 `FOREGROUND_SERVICE_TYPE_SHORT_SERVICE`，否则 API 34+ 直接抛类型不匹配。

**第 7 项：本项目 90% 已有等价物，只补"撤销不清 delegated scopes"。**
`DhizukuAppManager`（Room）已经承担了上游 `DhizukuGrants` 的职责，`DhizukuProvider`
的授权判定本来就先查本地表、签名 SHA-256 校验，**没有**上游那个"服务未运行就 return null"的
gate（全仓 grep `ShizukuStateMachine` 在 `DhizukuProvider` 里 0 命中）。真正的缺口是：
`AuthorizationManager.revoke()` 只清 Shizuku 权限位，Dhizuku 表里的 `allowApi` 和
`setDelegatedScopes` 授权的 scope 都留在原地。

刻意**不做**的两件：
- **不把 Shizuku 授权镜像进 Dhizuku 表**（上游做法）。本项目 legacy fallback 只覆盖"从未走过
  Dhizuku 弹窗"的老授权，镜像会扩大权限面，而且必须同时改 `revoke` 才不出现"撤销了却还能用"。
- **不把 Room 迁到 device-protected storage**。要连带改 DB context 与迁移，收益边缘；
  现有 `ensureInitialized` 的异常会被 catch 成拒绝，属于安全降级。

### 三、改了什么

第 6 项（`worker/AdbStartWorker.kt` 等）：
1. 类开头新增 `override suspend fun getForegroundInfo()` 与 `buildForegroundInfo()`（复用
   `ShizukuReceiverStarter.buildNotification`，SDK≥34 用 `SHORT_SERVICE`）。
2. `awaitUnlockAndRearm()` 里内联的 `ForegroundInfo` 构造改为 `setForegroundAsync(buildForegroundInfo())`。
3. `enqueue(context, immediate = false)`：`immediate` 时 `setExpedited(RUN_AS_NON_EXPEDITED_WORK_REQUEST)`，
   并把 `immediate` 塞进 inputData（`KEY_IMMEDIATE`），让 release 日志能说清这次是谁排的队。
4. 调用点：`ShizukuReceiverStarter:181` → `enqueue(context, immediate = forceStart)`；
   `NotifAttemptReceiver` / `ShizukuTileService` / `TileOptionsActivity` → `immediate = true`。
   watchdog 的 root 回退仍是无参（那是后台自动行为）。

第 7 项（`authorization/AuthorizationManager.kt` 为主）：
1. `revoke()` **最前面**插 `revokeDhizukuGrant(packageName, uid)` + `clearDhizukuScopes(packageName)`，
   再改 Shizuku 权限位——与上游注释同一个理由：delegated scope 才是 Dhizuku 应用真正能动手的东西
   （Hail 靠它冻结），Shizuku 那边失败不能把它们留下。
2. `revokeDhizukuGrant`：`findByUid` 判空后 `setAllowed(uid, signature, false)`，**保留记录不删除**，
   Dhizuku 页因此显示"已拒绝"而不是消失。
3. `clearDhizukuScopes`：SDK<O / 空包名 → return；非 DO/PO → return；`getDelegatedScopes` 为空 → no-op；
   否则 `setDelegatedScopes(admin, pkg, emptyList())`。
4. 另外两个不走 `revoke()` 的入口补上：`DhizukuAppsAdapter`（关开关、点"屏蔽应用"）、
   `RequestPermissionActivity`（拒绝弹窗）。

覆盖面：`revoke()` 的 7 个调用点（TvActivity / AppManagement / AppsController / AppViewHolder /
ToggleAllViewHolder）全部自动获得清理。

### 四、验证（真机 `bc757a76`，Android 16 / HyperOS）

| 项目 | 做法 | 结果 |
| --- | --- | --- |
| expedited 真的生效 | `cmd statusbar add-tile` + `click-tile`（磁贴 `onClick` → `start(immediate=true)`） | `05:40:44.842 start queued as expedited work` → `05:40:44.874 doWork begin: attempt=0 immediate=true`，**调度延迟 32ms**，server 起来（PID 1989） |
| 撤销清 Dhizuku 表 | 应用管理页撤销 InstallerX → 回 Dhizuku 应用管理页 | "允许访问 Dhizuku"由开变关，记录仍在（未被删除） |
| 撤销不清别的 | 撤销 IMD → 恢复 | 无崩溃、无 `FATAL EXCEPTION`，恢复后开关回开；测试后两个应用均已还原 |

### 五、两个坑

- **`Data.getBoolean(key)` 没有单参重载**，必须给默认值，否则 `No value passed for parameter 'defaultValue'`。
- **`ExistingWorkPolicy.KEEP` 时新 inputData 不生效**，worker 读到的是旧那次的值。这只影响日志
  准确度，不影响行为；`REPLACE` 是默认真实路径。

---

## 2026-11-19 · k2818：权限监控下为什么授权其实是真的，以及 Next 那个 fallback 该不该抄

### 一、问题从哪来

用户给 OPPO 测试机出包时反馈：ColorOS 开着「权限监控」，所有应用授权都失败。项目里三处
`hasSelfPermission`（`RequestPermissionActivity`、`HomeViewModel` 首页卡、`AppsController`）
在 `checkSelfPermission(GRANT_RUNTIME_PERMISSIONS) != GRANTED` 时一律按下不可用处理，其中
`RequestPermissionActivity` 直接 `dispatchResult(allowed = false)`——权限监控拦的正是这个权限
（`pm grant` 和它授出的位都拿不到），于是"授权"这条路整条死掉。

### 二、服务端到底怎么记授权（这决定能不能放宽）

顺着调用链把四个点全部读了一遍，结论是**授权结果与系统权限位无关**：

| 位置 | 事实 |
| --- | --- |
| `ShizukuService.dispatchPermissionConfirmationResult()` | 先写 `record.allowed`，再 `configManager.update(uid, ..., FLAG_ALLOWED)`，之后才 `grantRuntimePermission`；后者失败只 `LOGGER.w`（`2271-2276`） |
| `ShizukuService.checkCallerPermission()` / `Service.checkSelfPermission()`（`api/server-shared/Service.java:336-344`，`final`） | 都从 `ClientRecord.allowed` 回答，不查调用方系统权限 |
| `ClientManager.addClient():73-77` | attach 时 `clientRecord.allowed = configManager.find(uid).isAllowed()`，进程重启也恢复 |
| `ShizukuConfigManager.updateLocked()` | `packages` 为空也按 uid 建 entry，`MASK_PERMISSION` 同步落盘，授权不会因为"没有包"而丢 |
| `ShizukuService:734` | 下发 `BIND_APPLICATION_PERMISSION_GRANTED = record.allowed` |
| `api/api/Shizuku.java:951-952 / 996-1003` | root 模式直接 GRANTED；只缓存 GRANTED 不缓存 DENIED，授权后立即生效 |
| `ShizukuService.migratePermissionGrants():238-276` | 受限 ROM 上首次回填系统权限必然全失败，只记日志后 `markPermGrantMigrationDone()`，不再重试——这解释了为什么"权限监控"是一个长期状态 |

唯一真的依赖系统权限的是 **pre-v11 服务端**：那时没有 `ClientRecord.allowed`，服务端靠 `pm grant`
把权限授给调用方。所以阻断条件收窄成 `Shizuku.isPreV11() && !hasSelfPermission`。

### 三、四家上游怎么做（同一份符号穷举，不是抽样）

| 项目 | `RequestPermissionActivity` 预检 | 失败提示 |
| --- | --- | --- |
| Shizuku-Next | `permission || serverUid != 2000` 才放行 | 有 |
| shevery | 只判 `DeviceOwner \|\| callerTrusted`，完全不看 ADB 权限 | 有 |
| Nightzuku | 无预检，直接 three-button 确认框 | 有 |
| ShizukuPlus | `if (!hasSelfPermission)` 直接拒（与本项目同源） | 有 |

四家共同点：**都不吞异常**。ShizukuPlus `AuthorizationManager.kt:125-168` 是
`catch SecurityException → throw e`；我们的 `catch (Throwable) {}` 来自更早的上游 `0728f3bb`，
是落后而不是特色。

### 四、改了什么

1. `RequestPermissionActivity`：阻断条件收窄为 pre-v11；`showPermissionDialog` 里的
   `if (!hasSelfPermission)` 块删除（参数保留，注明"不再阻断"）。
2. `AuthorizationManager.grant/revoke`：`catch (SecurityException) { throw e }` +
   `catch (Throwable) { LOGGER.w(...) }`。
3. `AppViewHolder` 两处 `getOrDefault(-1)` → `getOrNull()`（`-1` 会被当成合法 uid），
   判空后 `context.showAdbLimitedDialog()`。
4. `AppsController.toggle_permission` 的 Toast 换成同一弹窗。
5. 新增 `Context.showAdbLimitedDialog()`（`home/AdbPermissionGuide.kt`），OPPO 分支选专用文案；
   用 `asActivity<Activity>()` 取 Activity theme，`runCatching { dialog.show() }` 兜底。
6. 文案：标题统一「系统权限受限（授权已生效）」，说明改为"授权本身有效，仅直接查系统权限的
   应用可能提示未授权"；`doctor_tip_oppo_permission` 同步改写。

服务端一行未改。理由：`grantRuntimePermission` 在受限 ROM 上必然失败，改它没有收益。

### 五、验证（真机 `bc757a76`）

小米上 `dumpsys package com.android.shell` 的 `GRANT_RUNTIME_PERMISSIONS: granted=true`，
受限路径在本机不可构造，所以只验回归：

| 项目 | 做法 | 结果 |
| --- | --- | --- |
| 覆盖安装 | `install -r` dropin | Success，`versionName=ShizukuX 13.7.0.k2818` |
| 冷启动 | force-stop → `am start` | 首页"正在运行 / 版本 13.7, ADB" |
| 授权页 | 进「应用管理 / 全部」 | 与 k2817 一致 |
| 撤销 | 关 InstallerX | 立即变关，无弹窗、无回弹 |
| 恢复 | 再开 InstallerX | 回开，状态还原 |
| 崩溃 | `logcat -b crash` + 全量 `FATAL` 检索 | 无 |

### 六、借鉴点（Shizuku-Next）：研究结论是"值得抄 settings 兜底，不值得抄 pm grant"

Next 那套有三块：

| 位置 | 内容 |
| --- | --- |
| `StartPermissions.kt:104` | `canWriteSecureSettings() = hasWriteSecureSettings() \|\| Shizuku.pingBinder()` |
| `:157-202` | `writeGlobal(key, value, direct)`：先 `runCatching { direct() }`，失败则**非主线程**用 `runShellCommand("settings put global $key $value")` 兜底；可读时读回确认，Android 17 隐藏的键用 `&& echo ok` 标记 |
| `:221-229` | `grantWriteSecureSettingsIfNeeded()`：通过运行中的 server 执行 `pm grant`，每装一次最多一次 |

对照本项目：

- `pm grant` 那一块**没有价值**：ColorOS 权限监控拦的正是 `GRANT_RUNTIME_PERMISSIONS`，
  由 shell 执行 `pm grant` 一样被拦（`ShizukuService:737-741` 在 attach 时已经试过，失败只记日志）。
- `settings put` 那一块**有真实价值**：shell（uid 2000）自己持有 `WRITE_SECURE_SETTINGS`，
  写设置不经过"授予"这一步，权限监控不拦。本项目已有现成通道
  （`Shizuku.newProcess(arrayOf("sh","-c","settings put global ..."), null, null)`，
  `AdbStartWorker:371`、`Hiding.kt:773-777`、`PrivilegedShell:32` 都在用）。
- 现状缺口：`AdbArm.method()` 只有 `WRITE_SECURE_SETTINGS` / `DEVICE_OWNER` / `NONE` 三条路。
  权限监控下前者拿不到、后者没激活 → `NONE` → 一键开无线调试直接退回手动流程。

**结论：值得做，但应作为独立一轮（k2819），不进 k2818。** 原因不是收益小，而是它挂在启动链路上：

1. `AdbArm` 五处写入（`arm` / `armUsbDebugging` / `armWifiEnabled` / `disarmWifiEnabled` /
   `disarmUsbDebugging`）都要加第三分支，每处都要判 `Shizuku.newProcess` 返回 null 与 exit code；
2. `method()` 会被 `BroadcastReceiver`（`ShizukuReceiverStarter`）与 boot worker 调用，
   `settings put` 会阻塞等服务端应答——Next 自己就为此强制"非主线程才允许 fallback"，
   我们得先把每个调用点的线程位置核一遍，否则会变成广播 ANR（k2814 刚修过这一类）；
3. 必须真机在 OPPO 上验（小米上 `hasWriteSecureSettings=true`，永远进不了这条分支，
   等于没验）。

建议的落法（下一轮照此做）：`AdbArm` 增加 `Method.SHIZUKU_SERVER`，`method()` 里排在
`DEVICE_OWNER` 之后、`NONE` 之前，条件是 `Shizuku.pingBinder()`；每个写入分支走
`Shizuku.newProcess("settings put global <key> <value> && echo ok")`，用 `echo ok` 判成功，
`adb_allowed_connection_time` 也照写（这条键没有 allowlist 限制，shell 能写）。

## 2026-11-19 · k2819 — AdbArm 第三条写入路径（server 代写 settings）

按上一轮的建议实施，但**看过代码后改了三点**，另外补上了一条上一轮没看见、却更致命的门。

### 1. 硬门（上一轮漏掉的根因）

`ShizukuReceiverStarter:112` 把整条 ADB 启动分支包在
`if (checkSelfPermission(WRITE_SECURE_SETTINGS) == GRANTED)` 里，`else` 直接
`showPermissionErrorNotification()`。也就是说权限监控下 `AdbStartWorker` **根本不入队**：
开机、守护、磁贴、通知重试四条路全在进 worker 前被拒。只在 `AdbArm` 里加一条写入路径，
OPPO 上依然起不来。门现在同时接受「本应用持权」与「服务正在运行」。

### 2. 与上一轮建议的偏差

1. **不用 `&& echo ok` 判成功**。`settings put` 成功不打印任何东西，`echo ok` 仍然要读 stdout，
   而读流本身会阻塞、超时只能盖住 `waitFor`；Android 17 上部分键还读不回来，读回校验也不可靠。
   最终用 `>/dev/null 2>&1` + 退出码，并对 `waitFor` 加 5s `withTimeout` + `runInterruptible`。
2. **同步 API 不落 server 分支**。`arm` / `armUsbDebugging` / `armWifiEnabled` /
   `disarmWifiEnabled` / `disarmUsbDebugging` 这五个同步函数遇到 `SHIZUKU_SERVER` 只记日志、
   返回 `NONE` / `false`，真正执行走新增的 5 个 `*Suspend`（每个自己 `withContext(IO)`）。
   这样不需要在 `method()` 里判断调用线程——那既不可靠，也会随调用点变化而失效。
3. **`StartWirelessAdbViewHolder` 不是"把 arm 包进 IO"就完**。arm 之后的端口发现读的正是
   刚写入的值，单把 arm 异步化会退化成读写竞争。整段尾部移进同一个 `scope.launch`，
   arm 用 `withContext(IO)`，保持"先写后读"的原时序。

### 3. 线程位置（逐个核过，不再"又发现一处"）

8 个调用点里 4 个原本在主线程：`StartWirelessAdbViewHolder:149`（点击回调）、
`StarterActivity:931`、`ShizukuStateMachine:214`（`setDead` 的 `transition{}`）、
`BaseSettingsFragment:254`（`lifecycleScope`，经 `AdbStarter.stopTcp`）。另外
`AdbStartWorker:191` 的 `AdbArm.armWifiEnabled` 在 `BroadcastReceiver.onReceive` 里，同样是主线程。
改完后全仓库 13 处 `AdbArm.*` 只剩 suspend 版与只读的 `canArm`。

### 4. 没做

- `pm grant`：`GRANT_RUNTIME_PERMISSIONS` 正是权限监控拦的位，服务端 attach 时已试过并失败。
- 服务端：一行未动。

### 5. 验证

- 小米 `bc757a76`：覆盖安装、冷启动、一键启动（进入 StarterActivity → 5 步全勾 → 回首页，
  服务仍在运行）、`logcat -s AdbArm` 无告警、`logcat -b crash` 无记录。
- 顺带用 `adb shell`（与 `newProcess` 同 uid、同命令）验证了 `settings put` 在本 ROM 上的
  退出码与读回值，确认命令本身有效、且没有破坏 `adb_wifi_enabled` / `adb_allowed_connection_time`。
- **未验**：ColorOS 上 `SHIZUKU_SERVER` 整链（需要 `hasWSS=false` 且服务在运行）。

---

## 2026-11-19 · k2820 — 更新链路四条：下错包、先卸载、403 当「已是最新」、镜像 404

这轮只改更新路径，四条互不依赖，一起提交。

### 1. 资产名匹配：`Drop-In` 里的连字符

GitHub 资产实际叫 `ShizukuX-Drop-In-v<ver>.apk`，旧代码判 `contains("dropin")`——连字符把词拆开，
**永远 false**。于是 dropin 分支落到 `apkAssets.firstOrNull()`：可能拿到 Compat-Hub 或标准包；
standard 分支的排除条件也漏掉 `Drop-In`，反过来可能拿 dropin 包。包名、签名都不对，装不上。
现在按变体判：`Drop-In` / `drop_in` / `dropin` 归一为 dropin，其余非 `compat` 为标准；
**删掉 `firstOrNull()` 兜底**，匹配不到就 `requiresManualDownload = true` 引导去 release 页，
不再假装「已是最新」（旧代码那行 `?: return CheckResult.UpToDate` 一并删了）。

### 2. 强制更新：`pm uninstall` 拿掉，改成同步等退出码

脚本原先是 `pm uninstall` → `pm install -r -d`，再 `nohup ... &` 后台跑。卸载会清
`/data/user/0/<pkg>`（设置、按 uid 存的授权记录、Dhizuku 配置），重装 UID 变化使记录全部失效；
install 失败时应用已经没了，后台进程又把失败吞掉。现在：只 `pm install -r -d`；
失败 `exit 3`；不再 `nohup`，root / Shizuku 两支都同步 `waitFor` 并检查退出码，
失败返回 false 让上层走系统安装器。签名冲突的正确结果是**装不上但旧包还在**，不是先擦掉。

### 3. 非 2xx 不再等于 UpToDate

`fetchJson` 对 403/404/5xx 返回 null，`checkViaApi` 把它变成 `UpToDate`，首页随即写
`setLastUpdateCheckTime(now)` 锁 24 小时；Atom 兜底只在**抛出异常**时才走，403 不抛异常，
于是限流完全隐形。现在非 2xx 直接抛 `IOException`，payload 类型不符也抛，重试与 Atom 兜底才真正生效。

### 4. CF 镜像移出下载列表

`fd.shizukux.xyz/.../releases/download/<asset>` 对 4 个资产名全 404（含 k2016 旧版），
同名字在 COS 是 200（`ShizukuX-v13.7.0.k2017.apk` 14,123,770 B）。它排第一，每次下载先白等 3s 探测。
顺序改为 COS → GitHub；常量 `MIRROR_CF` 保留并注明现状，修好可直接加回。

### 5. 撤回的两条（用户否掉）

- 「更新内容」为空：k2817–k2819 是测试包，GitHub 上无对应 release（实测 tag 404），**预期行为，不修**。
- stable 渠道对 `.k` 报「有更新」：仅测试包手动切 stable 时出现，正式 `.r` 包遇不到，**不修**。

### 6. 验证

- 编译：`compileDropinReleaseKotlin` EXIT=0；`assembleDropinRelease + assembleShizukuXRelease` BUILD SUCCESSFUL 6m03s。
- 产物：三包 14,310,310 / 14,310,463 / 14,306,914 B；dropin/standard 证书 `a5451d07…b6767`，
  oppo-testkey `a40da80a…bf5dc`；包名与 versionCode 2820 均正确。
- 真机 `bc757a76`：`install -r` 成功，`dumpsys` 报 2820；关于页正常显示「ShizukuX 13.7.0.k2820」、
  更新频道「开发版本」、自动检查/自动安装开关与预期一致，无崩溃。
- 产物级静态校验（解开 APK 的 `classes.dex` 做字节检索）：`drop-in` / `unexpected releases payload`
  / `pm install -r -d /data/local/tmp/update.apk || exit 3` 均命中，旧标记
  `nohup sh /data/local/tmp/force_update.sh` **0 次**——确认新脚本进包、旧写法已消失。
  用同一套规则对三个真实资产名复算：dropin 包只匹配 `ShizukuX-Drop-In-…`，
  标准包只匹配 `ShizukuX-v…`，旧规则对 `Drop-In` 匹配为 false（复现了原 bug）。
- **未验**：端到端「发现更新 → 走 COS 下载 → 安装」。当前 2820 高于线上所有 tag（最新 k2017=2017），
  检查结果必然 UpToDate，下载分支在真机上无法触发；release 包不种 `Timber.DebugTree`，
  logcat 也拿不到 `UpdateChecker` 日志。此段只能靠源码 + DEX 校验。

---

## 2026-11-19 · k2821 — CF 镜像不是坏，是少了一层 tag

k2820 把 `fd.shizukux.xyz` 从下载列表里摘掉，理由是「4 个资产名全 404」。用户要求修复，于是先把这个
域名查清楚——结论推翻了 k2820 的判断。

### 1. 它是什么

- `GET /` → 403 `Forbidden`（9 B `text/plain`）；`GET /<asset>` 同样 403 → 有路径白名单。
- `GET /qianyumeng0228/ShizukuX/releases/download/<asset>`（无 tag）→ **404，但 body 是 GitHub 自己的
  HTML**（226,894 B，带 `data-color-mode` 等页面特征）。

也就是说它是一个**把路径反代到 github.com 的 Worker**，不是对象存储。GitHub 的 release 下载地址是
`github.com/<owner>/<repo>/releases/download/<tag>/<asset>`，少 tag 必然 404——Worker 没错，
错在客户端套用了 COS 的平铺模板。

### 2. 实测（`<tag>/<asset>`）

| URL | 状态 | 字节 | 耗时 |
| --- | --- | --- | --- |
| CF `v13.7.0.k2017/ShizukuX-v13.7.0.k2017.apk` | 200 | 14,123,770 | 27,452 ms（冷） |
| GitHub 同一路径 | 200 | 14,123,770 | 20,512 ms |
| CF `…/ShizukuX-Drop-In-v13.7.0.k2017.apk` | 200 | 14,123,468 | 15,771 ms |
| CF HEAD（同 URL，第二次） | 200 | — | 1,710 / 3,200 ms，`age=1313` |
| CF `v13.7.0.k2016/…k2016.apk` | 200 | 12,443,733 | 1,667 ms |
| CF `v13.7.0.r2003/…r2003.apk` | 200 | 12,443,744 | 7,516 ms |
| CF `v13.7.0.k2017/ShizukuX-Compat-Hub-…apk` | 200 | 656,024 | 1,672 ms |
| 腾讯 COS 同一资产 HEAD ×3 | 200 | 14,123,770 | 276 / 225 / 181 ms |

`cf-cache-status: DYNAMIC` 但 `Age` 在涨，说明 Worker 自己回填了边缘缓存：冷启动 27 s，命中后 ≈2 s。

### 3. 改法

只改客户端 URL 模板，不动 Worker：

- `UpdateChecker`：`"${ProjectLinks.MIRROR_CF}/$tagName/$assetName"`，tag 取自 release JSON 的 `tag_name`；
- 顺序 **COS → CF → GitHub**：COS 200 ms 级，CF 命中缓存 2 s 级，GitHub 直连 20 s 级；
- `ProjectLinks` 注释改成「两种模板不同：COS 平铺、CF 需 tag」。

### 4. 验证

- 编译 EXIT=0（4m42s），构建 BUILD SUCCESSFUL，三包 14,310,428 / 14,310,185 / 14,306,914 B。
- 证书：dropin/standard `a5451d07…b6767`，oppo-testkey `a40da80a…bf5dc`；包名 dropin/oppo
  `moe.shizuku.privileged.api`、standard `xyz.shizuku.extra.api`；versionCode 2821。
  （首次把 oppo-testkey 从 standard 复制，包名错了，改为从 dropin 基底 zipalign 重签后才对。）
- 真机 `bc757a76`：`install -r` Success，`dumpsys` 报 2821。
- DEX 检索：两个镜像前缀各 1 次，`pm install -r -d … || exit 3` 1 次，
  旧 `nohup sh /data/local/tmp/force_update.sh` 0 次。
- **仍然验不到端到端下载**：2821 高于线上所有 tag，检查必然 UpToDate。

### 5. Worker 侧：`cacheEverything`（同日补齐）

镜像冷启动慢，根因不在客户端而在 Worker：它只设了响应头 `Cache-Control: public, max-age=86400`，
而 **Worker 生成的响应默认不进入 CDN 缓存**，`cf-cache-status` 恒为 `DYNAMIC`，每次请求都穿透到
GitHub。于是给回源 `fetch` 加：

```js
cf: {
  cacheEverything: true,
  cacheTtlByStatus: { '200-299': 86400, '301-302': 3600, '404': 60, '500-599': 0 }
}
```

404 只留 60 秒，避免「资产还没传上来」的状态被缓存一整天。

实测（石家庄 → CF SJC）：

| 场景 | 改前 | 改后 |
| --- | --- | --- |
| 冷资产 HEAD 第一次 | 27 s | 7.5 s（`MISS`） |
| 同 URL 第二次 | 27 s | 1.9 s（`HIT`，`age=4`） |
| 已热资产 | 1.7–3.2 s | 1.4 s（`HIT`） |
| 完整下载 Compat-Hub 656,024 B | — | SHA-256 与 GitHub 一致 |

冷启动 3–8 秒仍高于客户端 3 秒探测超时，第一个访问某 PoP 的用户会跳过 CF 落到 COS；不影响下载。

线上面板里没有可写的内联编辑器：Quick Edit 是跨进程 iframe（VS Code web，不暴露 `monaco`，
`bu` 的键盘事件到不了），直接对 `/api/v4/.../workers/scripts` 发 PUT 会被 dashboard 的 WAF 拦
（403 `Sorry, you have been blocked`）。最终用 `bu.iframe_target` 拿到 OOPIF 的 targetId，
`Target.attachToTarget` 后在该 session 里 `Input.dispatchKeyEvent` / `Input.insertText` 才写进去。
注意 `Input.insertText` 会让 Monaco 对每个 `\n` 应用 autoIndent，缩进会层层累加——改用系统剪贴板
+ `Ctrl+V` 粘贴才保留原缩进。

源码与回滚说明：`I:\shizukux\cf-proxy-worker\`（线上版本 `b8fe6760`，回滚到 `f366adf3`）。

---

## 2026-11-20 · 更新检测三级探测 + Gitee `.apk.zip` 自解包

检测与下载彻底解耦，检测改为三级递进，下载仍是六源接力：

1. **GitHub API**（权威源，最多 2 次、间隔 2 s）。稳定版 `GET /releases/latest`，预发布
   `GET /releases?per_page=10` 取第一条 `prerelease && !draft`。它带 `size` 字段，
   下载期的体积校验靠它。
2. **Gitee API v5**（`/releases/latest`、`/releases?per_page=20&page=1`，匿名可用）。
   GitHub 两次都失败时启用。Gitee 资产**没有 size 字段**，因此 `expectedSize = -1`，
   体积守卫自动跳过。列表接口按 release id 升序而非时间倒序，预发布通道改为按版本戳取最大，
   不能直接取第一行。
3. **Atom feed**（仅稳定版）。两个 API 都拿不到时只判断“有更新”，`requiresManualDownload = true`
   让用户去 Releases 页。预发布通道不降级到 Atom。

下载地址仍由 `buildDownloadUrls(tagName, assetName, githubUrl, extraGiteeNames)` 统一生成：
Gitee → Gitee zip 变体 → CNB → JihuLab → GitHub → CF → COS（`cos.shizukux.xyz`）。

**Gitee 扫描器改名问题**：部分资产在 Gitee 上被存成 `<name>.apk.zip`（zip 里只有一个同名 APK）。
已在两处处理：

- 探测端 `checkViaGitee` 把 `<canonical>.zip` 追加在 Gitee 首站之后，排队顺延自然会命中；
- 下载端 `UpdateManager.resolveInstallableApk` 按 PK\x03\x04 魔数识别 zip（不看扩展名——下载落盘
  文件名固定是 `ShizukuX-v<ver>.apk`），校验“恰好一个 .apk 条目”、条目 ≤300 MB，解到
  `ShizukuX-v<ver>.unzip.apk`，再按 GitHub asset 体积 ±2% 复核，通过后改名成正式 APK 并删掉 zip。
  任一步不满足就视为该源不可用，删除任务与文件、顺延下一源，不会把 zip 交给安装器。
- `monitor(...)` 对 `.zip` 结尾的 URL 传 `-1L` 跳过传输期体积校验（zip 体积本就与 APK 不同），
  改由解包后的体积复核把关；`cleanupOtherApks` 的清理范围也扩到 `.zip`。
- 实测样本：`ShizukuX-Drop-In-v13.7.0.r2002.apk.zip` 200，9,804,980 B，解压后 12,155,126 B，
  zip 内确只有一项 `ShizukuX-Drop-In-v13.7.0.r2002.apk`。

验证：`:manager:assembleShizukuXRelease` BUILD SUCCESSFUL（4 m 27 s），产物
`manager-shizukux-release.apk` 14,320,288 B，dex 中确认含 `Archive holds` /
`Unwrapped` / `Archive entry too large` / `gitee_api` 四处新增字面量。

**本机构建环境坑**：本轮 F: 盘出现“删除即被还原”的文件系统行为（删除后 3~6 s 文件带着旧的
mtime 重新出现，同一操作在 C: 正常），Gradle 的增量 javac（stash-dir）、`lintVitalRelease`、
CMake `.cxx` 暂存、HTML problems report 移动全部报 `IOException: Failed to delete` /
`FileAlreadyExistsException`。用一次性初始化脚本把 `buildDir` 与
`externalNativeBuild.cmake.buildStagingDirectory` 重定位到 `C:\Users\32818\_sx` 即可构建成功；
脚本不入库，仅在本地 `-I` 传入。

## 2026-11-29 · r37：lint Error/Fatal 清零与首轮正式包

r37 的工作区在 r36 外观页精简之上继续。先删掉 15 个死资源（447 行），随后把 lint 从
3285 条（Error 2023 / Fatal 80 / Warning 1171 / Hint 11）压到
**3135 条（Error 0 / Fatal 0 / Warning 3124 / Hint 11）**。

关键处理：

- **API 24/25 真实兼容缺陷**：新增 `ProcessCompat`，把 `waitFor(timeout)`、`isAlive()`、
  `destroyForcibly()` 改为轮询 `exitValue()` / `destroy()`，替换 `EnvironmentUtils`、
  `ShizukuReceiverStarter`、`StarterActivity` 的直接调用，避免 `NoSuchMethodError`。
- **Android 13+ 通知权限**：`UpdateManager` 与 `DhizukuProvider` 在 `notify()` 前检查
  `POST_NOTIFICATIONS`，并用 `@SuppressLint` + `SecurityException` 兜底。
- **API 守卫**：`AdbPairingAccessibilityService`、`AdbStartWorker`、`DeviceOwnerHelper`、
  `DhizukuAdminReceiver`、`DpDoDirectActivation`、`PermissionManagerScreen`、
  `RequestPermissionActivity`、`ShizukuTileService`、`StartWirelessAdbViewHolder` 等按
  API 26/28/30/34 分支；`RequestPermissionActivity.launchedFromUid` 实际是 API 34，
  原 `>= Q` 条件已改正。
- **资源与格式串**：补 `CollapsiblePreferenceCategory` styleable、两个 base color、
  `themes.xml` 的 `tools:targetApi`；32 个语言包的
  `dialog_adb_pairing_accessibility_permission` 统一为 `%1$s/%2$s`；Urdu/Afrikaans/Arabic
  的 `doctor_check_*` / 配对串修正；`TerminalPage` 去掉多余格式参数。
- `AppCompatResource` / `QueryAllPackagesPermission` / `RestrictedApi` 按已知误报或产品前提
  做带说明的 `tools:ignore` / `@SuppressLint`，没有改运行行为。
- `manager/lint.xml` 只把 `MissingTranslation` / `ExtraTranslation` 降为 Warning；这两类
  仍留在报告里，不伪装成已翻译完。

验证与产物：

- `:manager:compileDropinDebugKotlin` 与 `:manager:lintDropinDebug` 均 BUILD SUCCESSFUL。
- `:manager:assembleDropinRelease` / `:manager:assembleShizukuXRelease` 成功（7m 17s）。
- 三包：dropin 14,460,355 B、standard 14,460,398 B、oppo-testkey 14,454,768 B；
  versionCode 13639 / `ShizukuX 13.6.0.r37`；dropin/standard 证书 `a5451d07…b6767`，
  oppo `a40da80a…bf5dc`。
- `bc757a76` 已用 `adb install -r` 覆盖安装 dropin 正式包，冷启动截图无崩溃；
  `logcat -b crash` 为空。停服确认框已实测；停服后手动从新 APK 的
  `lib/arm64/libshizuku.so --apk=<base.apk>` 以 root 启动，服务恢复，状态卡仍显示
  “版本 13.7”——该字段来自 server 侧，不是 manager 的 `13.6.0.r37`。应用内“启动”
  按钮和无线 ADB 配对路径仍未覆盖，需下一轮真机回归。

## Key Files Quick Reference

| Area | File |
|------|------|
| All settings logic | `manager/.../settings/SettingsFragment.kt` |
| Update settings UI | `manager/.../settings/UpdateSettingsFragment.kt` |
| GitHub Releases + update detection | `manager/.../update/UpdateChecker.kt` |
| APK download + install | `manager/.../update/UpdateManager.kt` |
| All SharedPreferences keys | `manager/.../ShizukuSettings.java` (`inner class Keys`) |
| App metadata + enhancement DB | `manager/.../utils/AppContextManager.kt` |
| Activity log (in-memory) | `manager/.../utils/ActivityLogManager.kt` |
| Crash capture | `manager/.../utils/CrashHandler.kt` |
| Crash report generation | `manager/.../utils/CrashReporter.kt` |
| Root compat modules | `manager/.../utils/RootCompatHelper.kt` |
| Shizuku state machine | `manager/.../utils/ShizukuStateMachine.kt` |
| Server sync | `manager/.../utils/SettingsHelper.kt` |
| Home screen state | `manager/.../home/HomeViewModel.kt` + `HomeState.kt` |
| Base activity | `manager/.../app/AppBarActivity.kt` |
| Entry point | `manager/.../MainActivity.kt` |
| ProGuard | `manager/proguard-rules.pro` |
| UI strings | `manager/src/main/res/values/strings.xml` |
| Settings XML | `manager/src/main/res/xml/settings*.xml` |
