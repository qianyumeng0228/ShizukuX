# Changelog

All notable changes to ShizukuX (formerly ShizukuPlus) are documented here.

## [Unreleased]

### 🧹 Build / Lint

- **Cleared all lint Error/Fatal findings for the manager** — final `lintDropinDebug` is
  `Error 0 / Fatal 0` (Warning 3124, down from 3285 total). Real code fixes include API 24/25
  `Process` compatibility, Android 13+ notification permission checks, deprecated
  `onBackPressed()` removal, API 34 `launchedFromUid` guard correction, module path canonical
  containment, and locale format-string repairs. `MissingTranslation` / `ExtraTranslation` stay
  as Warning because the translation set is intentionally partial; they are not suppressed as
  errors.

### 🔒 Security

- **Ported the upstream ShizukuPlus security fixes reported in [#7](https://github.com/qianyumeng0228/ShizukuX/issues/7)** — Fake Local ADB now proves key possession (full PKCS#1 v1.5 signature check, 30 s handshake timeout, bounded signature attempts) instead of trusting a decrypt-and-compare token tail, and pairing prompts are per-request with a 60 s timeout and an MD5 fingerprint; any app could steer a service start by handing launch-mode/port extras to the exported `StarterActivity`, which is now unexported behind a no-extras trampoline; the ADB private key is excluded from settings backups; an OS grant of the API permission now only counts when a ShizukuX / Drop-In / Compat Hub package defines it as dangerous, and root mode no longer auto-allows every attached client; third-party access to other apps' private data and to personal data (Storage Bridge, app inspector, privileged data source, backup/restore, device control, temp-debug patching) now requires the two new "Unrestricted app data" / "Personal data & device control" developer options, with archive entries vetted before extraction.
- **Removed the inherited Sentry DSN from `gradle.properties`** ([#6](https://github.com/qianyumeng0228/ShizukuX/issues/6)) — crash reports no longer go to the upstream ShizukuPlus Sentry project. The DSN now comes from the `SENTRY_DSN` CI secret, and builds without it simply skip crash reporting.

### 🐛 Bug Fixes

#### Server / Service
- **Re-verified the shell/rish consent re-implementation (`32382e89`) across every client type** — rish/shell, root/su, normal app clients, and Dhizuku clients each go through their own already-uid-verified path; no remaining spoofing or persistence gap found. Fixes "Allow always" not persisting ([#420](https://github.com/thejaustin/ShizukuPlus/issues/420)) and the underlying re-implementation request ([#416](https://github.com/thejaustin/ShizukuPlus/issues/416)).
- Fixed a stale code comment in `ShizukuService.checkCallerPermission()` still describing the deleted notification-based shell-consent flow.
- **Fixed the build.prop Redirection module silently doing nothing** — it staged its writable shadow copies under `/data/adb/shizuku/` (0700 root), which the server (shell UID 2000) can't create or write, so the `mkdirs`/copy failed *and* the command path was still rewritten to that dead location. Shadows now stage in `/data/local/tmp/shizuku_proxy`, and the original path is only rewritten once the writable copy actually exists. ([`ed188594`](https://github.com/thejaustin/ShizukuPlus/commit/ed188594))
- **Fixed Firewall Success Mocking never applying a real rule for per-app blocks** — one of three duplicate `iptables --uid-owner` handlers passed `POLICY_ALLOW_METERED_BACKGROUND` (value 4) to `setUidPolicy`, which is the *opposite* of a restriction and throws `IllegalArgumentException` on modern AOSP, so no policy was ever set. The three handlers are consolidated into a single `mapIptablesToNetworkPolicy` helper using the correct reject value. ([`ed188594`](https://github.com/thejaustin/ShizukuPlus/commit/ed188594))

#### Manager App (UI)
- **Fixed authorized-apps count briefly showing "0" on cold start** — `HomeState.grantedAppCount` now starts as `null` (not loaded) instead of `0`, so the home screen shows a loading state instead of a wrong count before the real value arrives. ([#424](https://github.com/thejaustin/ShizukuPlus/issues/424))
- **Fixed Watchdog unable to recover from a full process freeze** (Samsung One UI "Sleeping apps" and similar OEM freezers kill the entire manager process on screen lock, taking Watchdog down with it) — added an external `AlarmManager`-based re-arm (`WatchdogAlarmReceiver`, every 15 min) that's dispatched by the system rather than anything inside the frozen process, so it can restart the service even after a full process kill. Mitigation, not a complete fix — see the [Watchdog wiki section](https://github.com/thejaustin/ShizukuPlus/wiki/Service-Connection#watchdog). ([#415](https://github.com/thejaustin/ShizukuPlus/issues/415), [#417](https://github.com/thejaustin/ShizukuPlus/issues/417))
- **SU bridge redeploy now also triggers whenever the privileged service starts**, not only on app self-update — covers devices where the service wasn't running yet at update time (Xiaomi/HyperOS, Samsung One UI). Follow-up to [#423](https://github.com/thejaustin/ShizukuPlus/issues/423) (`9dba4bd3`).
- **Compat Hub install failures now show a specific reason** for insufficient storage and unsupported CPU architecture, on top of the existing signing-conflict detection. Follow-up to [#412](https://github.com/thejaustin/ShizukuPlus/issues/412).
- **Update download failure notifications now distinguish cause** (insufficient storage, interrupted/unresumable transfer, network/HTTP error) instead of one generic "download failed" message. Follow-up to [#414](https://github.com/thejaustin/ShizukuPlus/issues/414).
- Fixed two dead in-app help links pointing at wiki pages that no longer exist (`wiki/Setup`, `wiki/Supported-apps`) — now point at real pages/sections.
- **Fixed the app icon's plus badge being almost entirely invisible on real devices** (confirmed via an on-device Samsung One UI notification-icon screenshot) — it was positioned to match the flat, non-adaptive uploaded image pixel-for-pixel, which sits outside the ~66dp/108dp circular safe zone real adaptive-icon mask/notification-icon compositors apply. A flat unmasked preview never caught this. Repositioned the plus to a spot verified against an actual circular-mask simulation; the cat/hexagon stay at their original scale and position.
- **Dev/Beta update channel could get stuck on a stale prerelease** — it always preferred the newest *prerelease*-flagged release over the newest release overall, even after a newer *stable* release had since been cut. Now compares actual version codes and takes whichever is genuinely newer. (Follow-up to the r2287-era Dev/Beta fix below — same function, a different edge case.)
- **Fixed the home ↔ authorization swipe** — four separate issues stacked on the manager's pager: a tap that turned into a swipe still buzzed (press released on `DOWN`, and a claimed swipe never delivers `MOVE` to the host, so "never moved" stayed true — now judged on the actual `rawX/rawY` delta at `UP`); the home page was missing the swipe modifier, so its vertically scrollable RecyclerView ate most of the horizontal travel; `dispatchRawDelta` had no clamp and could push `currentPage` past a neighbour mid-drag, so one flick advanced two pages — now settled from the gesture's start page and capped at one page; and the pressed card never got its scale released once the pager claimed the gesture, leaving the page shrunk for the whole swipe. Claim threshold is 0.7 touch slop, drag travel is no longer limited to 40% of the screen, and settle is 170 ms for flicks / 240 ms for drags. On device: 762 frames, 0 jank, 90th 17 ms, 99th 20 ms, 0 missed vsync.
- **A start the user asked for now runs as expedited work** — `AdbStartWorker.enqueue()` had no expedited path, so a tap on the tile, the retry notification or the tile's options screen queued ordinary background work that the scheduler was free to hold until the app was next opened. Immediate callers now pass `immediate = true`, which sets `OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST` (still runs if the quota is gone) and supplies `getForegroundInfo()` for the Android 11-and-lower foreground-service path. The foreground type matches this project's manifest (`shortService`, not upstream's `specialUse`), or API 34+ throws a type mismatch. On device the queued work reached `doWork` in 32 ms. The worker now logs which queue it came from (`ShizukuX/AdbStartWorker`, visible in release builds).
- **Authorization no longer fails on ROMs that block the ADB runtime permission** — the request dialog used to dispatch a denial whenever `GRANT_RUNTIME_PERMISSIONS` was not held, which is exactly what ColorOS/OxygenOS permission monitoring causes. The server writes `ClientRecord.allowed` and `FLAG_ALLOWED` *before* attempting `grantRuntimePermission`, and both `checkCallerPermission()` and `Service.checkSelfPermission()` answer from that record, so the grant is real even without the OS permission; only a pre-v11 server (which grants through `pm`) still refuses. `AuthorizationManager.grant/revoke` now rethrows `SecurityException` instead of swallowing it, so a refused management action shows the shared explanation dialog rather than silently flipping the switch back, and the home status card / doctor report "system permission is limited" instead of claiming apps cannot work.

#### Device Owner (Dhizuku mode)
- **Device owner activation now tries the shell identity first, matching upstream Dhizuku** — it takes this process's `DevicePolicyManager`, reflects the private `mService`, wraps the binder with `ShizukuBinderWrapper`, and runs `forceUpdateUserSetupComplete` / `setActiveAdmin` / `setDeviceOwner` as uid 2000. The app-identity path remains as a fallback, and a failed `cmd role add-role-holder` no longer aborts the whole activation.
- **Corrected the "remove all accounts first" requirement** — AOSP's `checkDeviceOwnerProvisioningPreConditionLocked` nests the account, work-profile and non-system-user checks *inside* the `hasUserSetupCompleted` branch of `isAdb`, so zeroing `user_setup_complete` skips all three. No accounts need to be removed, and no work profile deleted.
- **Ruled out the signature as the OPPO blocker** — the `-oppo-testkey` build and Dhizuku's official `-testkey` v2.13.0 share certificate SHA-256 `a40da80a…f5dc`; any ROM that admits Dhizuku admits this build.
- **Restoring `user_setup_complete` now also refreshes DPMS's in-memory state** through `forceUpdateUserSetupComplete`, instead of only writing the secure setting.
- **The role-qualification bypass is now closed in `finally`** — it was previously left open, which let any app on the device skip Role qualification.
- **The boot restore no longer runs inside a broadcast** — it used to keep a `goAsync` receiver open for up to 90 s while waiting for the shell. On a real restart the platform posted a broadcast ANR 60 s in (`anrType=broadcast`), so the whole restore was working in a window the system had already given up on. The waiting now runs in a short-lived foreground service (`BootRestoreService`); the receiver reads preferences, queues the service and returns in milliseconds. The wait itself went from 90 s to 180 s.
- **A remembered auto-rotate value is now enough to restore on its own** — it used to count only when a forced rotation, hiding or force-dark rule existed, so a user who had only switched auto-rotate off in this app got it turned back on by the platform at every restart with nothing to undo it.
- **Switch writes are verified and repeated** — `restored=true` used to mean "the command was issued", while the device still reported 1 two minutes later: a write six seconds into boot is accepted and then rewritten back by the system as it finishes starting. Each write is now read back after five seconds and repeated up to six times, and the outcome is logged under `ShizukuX/BootRestore` (readable in release builds, unlike Timber).
- **`LOCKED_BOOT_COMPLETED` is no longer handled** — the preferences are in credential-encrypted storage and unreadable before the first unlock; reading them there risked throwing. The pre-unlock start stays with the direct-boot ADB starter.
- **Revoking an app now also revokes its Dhizuku grant and clears its delegated scopes** — `AuthorizationManager.revoke()` only cleared the Shizuku permission bits, so a Dhizuku app kept its `allowApi` row and its `setDelegatedScopes` grants (the thing that actually lets it act — Hail freezes with them) after the user revoke. Dhizuku access is now cleared first and always; the record is kept (so the Dhizuku list shows "denied" rather than dropping the app), while delegated scopes are emptied. The Dhizuku-management toggle and the permission dialog's deny path got the same clearing, since neither goes through `revoke()`.

#### ADB start on restricted-permission ROMs

- **A background start no longer requires the app to hold `WRITE_SECURE_SETTINGS`** — `ShizukuReceiverStarter` used to gate the entire start on that permission and show a notification instead, so `AdbStartWorker` never even ran — the normal state on ColorOS/OxygenOS with permission monitoring on. The gate now also accepts a running server, and `AdbArm` gained a third route, `Method.SHIZUKU_SERVER`, that writes `ADB_ENABLED` / `adb_wifi_enabled` / `adb_allowed_connection_time` as shell through the server (`settings put`). The server is UID 2000 and holds the permission itself, so this is a write, not a grant, and a ROM that blocks the grant does not block it. The split follows Shizuku-Next's `canWriteSecureSettings` / `writeGlobal`, but with the project's own bounded 5 s wait instead of Next's unbounded synchronous read, and output discarded in favour of the exit status (`settings put` prints nothing on success and some keys cannot be read back).
- **The pairing assistant is only used when AdbArm has no route at all** — the starter screen decided `autoWireless` from `!hasWriteSecureSettings`, so on a restricted ROM it always clicked the switch by hand even when a server route existed, making the new route unreachable from the UI. Both call sites now ask `AdbArm.canArm()`, which covers direct, Device Owner and server.
- **No server write can run on the main thread** — the home one-tap card, the starter's auto-enable step, the state machine's stop path and the unlock receiver could all reach the write synchronously (two of them from a `BroadcastReceiver`). Each now hops to `Dispatchers.IO`, and the home card's port discovery moved into the same coroutine so it still reads what `arm` just wrote instead of racing it.

#### Software update

- **Update downloads no longer pick the wrong APK variant** — release assets are named `ShizukuX-Drop-In-v<ver>.apk`, and the drop-in branch matched on `contains("dropin")`, which never matches `Drop-In` (the hyphen splits the word). The matcher fell through to `apkAssets.firstOrNull()`, so a drop-in install could download the Compat-Hub or standard APK, and the standard branch could take the Drop-In build. Matching is now per variant (`Drop-In` / `Compat-Hub` / plain `ShizukuX-v`), with no fallback: an unmatched release still reports the update but sends the user to the release page instead of handing over an APK that cannot be identified.
- **The force-update path no longer uninstalls the app first** — `UpdateInstaller` ran `pm uninstall` before `pm install -r -d`, which clears `/data/user/0/<pkg>` (settings, per-uid authorization records, Dhizuku configuration), gives the reinstall a new UID and invalidates every stored app authorization; a failed install then left the app gone with no message. The script now only replaces the APK in place (`pm install -r -d`), exits non-zero when the install fails, and is no longer `nohup`'d — the exit status now reaches the caller, and a signature conflict falls back to the system installer instead of silently wiping data.
- **A non-2xx GitHub response is no longer reported as "already up to date"** — `fetchJson` returned null for 403/404/5xx, `checkViaApi` turned that into `UpToDate`, and the home screen locked that answer in for 24 hours; the Atom fallback only ran on a thrown exception, so a rate-limited API stayed invisible. Non-2xx now throws, so the retry and the Atom fallback actually run.
- **The Cloudflare mirror now gets the release tag it requires** — `fd.shizukux.xyz` is a GitHub reverse proxy, not a flat object store, so the working path is `/qianyumeng0228/ShizukuX/releases/download/<tag>/<asset>`. The download list used the COS shape (`/<asset>`, no tag), GitHub therefore answered 404 and the mirror looked dead. With the tag it serves the APK (verified 200 for `k2016`, `r2003`, `k2017` and both the plain and Drop-In assets, byte-identical to GitHub). Order is COS first (≈200 ms), Cloudflare second (≈2.5 s warm edge cache, ≈27 s cold), GitHub last.

### ✨ Enhancements

#### Server / Service (Root Compatibility)
- **SU Bridge now performs real framework operations instead of only mocking success**, with a graceful fallback to mocked success only when the real operation genuinely can't run at shell UID:
  - **`iptables --uid-owner` → real per-app network restriction.** Maps to `INetworkPolicyManager.setUidPolicy` (metered-background reject) *stacked with* the `cmd netpolicy` data-saver blacklist for a broader per-UID block, instead of pretending the kernel netfilter rule succeeded. ([`ed188594`](https://github.com/thejaustin/ShizukuPlus/commit/ed188594))
  - **Magisk `resetprop` → real `SystemProperties` set/read.** `resetprop <name> <value>` applies the property (visible in real `getprop`) and `resetprop <name>` returns the live value; deletes and read-only/SELinux-blocked props fall back to mocked success. ([`ed188594`](https://github.com/thejaustin/ShizukuPlus/commit/ed188594))
  - **`chmod`/`chown` attempt the real operation first.** Targets the server can actually modify (app data, `/data/local/tmp`, `/sdcard`) are changed for real; only privileged targets that need root fall back to mocked success so callers don't error out. ([`ed188594`](https://github.com/thejaustin/ShizukuPlus/commit/ed188594))
- **`toybox`/`toolbox` multiplexer calls are now unpacked like `busybox`** — applets invoked as `toybox mount …` / `toolbox iptables …` (the modern AOSP default) now hit the same interception hooks as when the applet is called directly, instead of bypassing them. Unlike busybox, no fake version string is emitted since these are the real system binaries.

#### UI / UX
- **App icon plus badge repositioned** to match the intended design and separated back out into its own semi-transparent overlay layer (was previously baked into the flattened artwork at the wrong position).
- **Themed Icons (Material You) now scoped to just the plus badge** rather than the whole icon — the monochrome layer Android re-tints for Themed Icons no longer includes the cat/hexagon, since the platform re-tints the entire monochrome layer as one flat color and there's no way to theme only part of it.
- **New onboarding step**: "Themed app icon" toggle (defaults on) with a direct link to your launcher's icon-theming settings.
- **New wiki page: [Permissions](https://github.com/thejaustin/ShizukuPlus/wiki/Permissions)** — every permission Shizuku+ requests, mapped to the feature it powers and why.

#### Developer Experience
- **Release notes restyled** to Keep a Changelog's category vocabulary (Security → Breaking → Added → Fixed → Other), based on researching upstream Shizuku, the thedjchi sibling fork, and NewPipe's conventions.
- Added `.github/pull_request_template.md` and `CONTRIBUTING.md`.
- Repo description, topics, and homepage updated on GitHub for discoverability.

## [v13.6.0.r2287]

### 🐛 Bug Fixes

#### Manager App (UI)
- **Fixed a launch crash on some OEM builds** (observed on Samsung OneUI 3.1/Android 11): notification icons that used a theme-attribute tint (`android:tint="?attr/..."`) could fail to render in the system's own theme context, throwing `RemoteServiceException: Couldn't create icon StatusBarIcon` and crashing the app outright. Found and fixed 4 affected icons (`AutomationService`'s foreground notification plus 3 others reused across update/wireless-ADB notifications). Added `scripts/dev/check-notification-icons.sh` (wired into `scripts/dev/lint.sh`) and a JUnit regression test so this class of bug can't silently reappear. ([#422](https://github.com/thejaustin/ShizukuPlus/issues/422))
- **Fixed Update channel: Dev/Beta channel silently tracking the same release as Stable.** This is a regression of the earlier r2248-era fix below — `checkViaApi()` picked the newest release *by creation date* instead of by its `prerelease` flag, so once a stable release was cut, the dev/beta channel converged on it too. Also fixed the underlying CI bug: `gh release create` computed `IS_PRERELEASE` for the build flavor but never passed `--prerelease` to the release itself, so every published release was `prerelease: false` regardless of channel. ([#407](https://github.com/thejaustin/ShizukuPlus/issues/407))
- **SU Bridge self-test now shows the actual deploy failure reason** (exit code/stderr) instead of a generic "could not deploy" message — the detail was already being captured to logcat but never reached the dialog users actually see/report. ([#402](https://github.com/thejaustin/ShizukuPlus/issues/402))

## [Unreleased / Build r2248+]

### 🐛 Bug Fixes

#### Server / Service
- Fixed `attachApplication` (binder code 17) dead-code regression that caused ALL API v13+ clients to fail. Affected: Morphe, InstallerX Revived, Droid-ify, ObtainX, Obtainium, MT Manager APK install, Termux `rish`. ([#406](https://github.com/thejaustin/ShizukuPlus/issues/406), [#394](https://github.com/thejaustin/ShizukuPlus/issues/394), [#392](https://github.com/thejaustin/ShizukuPlus/issues/392), [#391](https://github.com/thejaustin/ShizukuPlus/issues/391), [#387](https://github.com/thejaustin/ShizukuPlus/issues/387), [#386](https://github.com/thejaustin/ShizukuPlus/issues/386))
- Fixed shell consent (`rish`/`adb`) not persisting after `Allow always` tap. Callers are now identified by UID via `Os.getuid()` fallback even when PM lookup fails. ([#391](https://github.com/thejaustin/ShizukuPlus/issues/391), [#398](https://github.com/thejaustin/ShizukuPlus/issues/398))
- Fixed SU bridge self-test failing due to writing to an already-open file descriptor. ([#402](https://github.com/thejaustin/ShizukuPlus/issues/402))
- Fixed Live Activity notification reappearing after disabling the toggle. ([#400](https://github.com/thejaustin/ShizukuPlus/issues/400))
- SU bridge: removed the `id()`/`whoami()` shell function mocks from the dynamic Magisk-mode injection header — they were shadowing the real coreutils binaries for every `sh -c` call routed through the bridge, not just root-check probes.
- Fixed `newProcess()` dropping the entire boot environment (`BOOTCLASSPATH`, `ANDROID_DATA`, `ANDROID_ROOT`, etc.) when Magisk mocking is enabled and the caller passes a `null` env — it now seeds from `System.getenv()` before appending the Magisk vars, instead of replacing the env outright. Fixes spawned `app_process` children dying instantly with `ANDROID_DATA environment variable unset`. ([#410](https://github.com/thejaustin/ShizukuPlus/issues/410))

#### Manager App (UI)
- **Eliminated black screen flash** on every theme/accent/icon/blur change — settings screen now recomposes in-place without `Activity.recreate()`. ([#407](https://github.com/thejaustin/ShizukuPlus/issues/407) adjacent)
- Fixed Update channel: Dev/Beta channel now correctly fetches pre-releases and selects the right APK (Plus vs Drop-In). ([#407](https://github.com/thejaustin/ShizukuPlus/issues/407))
- Fixed bottom navigation bar overlapping: Feature Hub, Settings list, Activity Log, and App search bar. 
- Fixed Dhizuku Mode toggle not persisting state immediately on change.
- **Fixed "Shizuku is running" status icon** rendering as a garbled server-rack-and-checkmark mashup — reverted to the clean circle-checkmark glyph.
- **Fixed One-handed mode squeezing all content into the bottom-right corner** — the scale-down pivot was anchored at the corner instead of bottom-center, the actual Samsung OneUI behavior. Affected both Home and Settings.
- **Fixed update downloads appearing to hang instead of prompting to install** — the silent-install attempt (via root/Shizuku) had no timeout, so a stuck root prompt or dead Shizuku binder wedged the coroutine forever with no fallback to the system installer. Now falls back after 5s.
- Fixed update download progress notification vibrating/alerting on every 500ms progress tick instead of only once.
- **Manual crash reports were shipping with empty log sections** (`[#405](https://github.com/thejaustin/ShizukuPlus/issues/405)`, `[#397](https://github.com/thejaustin/ShizukuPlus/issues/397)`, `[#317](https://github.com/thejaustin/ShizukuPlus/issues/317)`) — the logcat tail filter (`*:S AndroidRuntime:E ...`) silenced everything by default and only allow-listed tags that didn't match real crash output. Now captures the last 300 unfiltered lines of the app's own logcat.
- Fixed `showStartAdbHome()` defaulting to `true` in Java while its XML preference (`show_start_adb_home`) defaults to `false` — first-run users saw the "Start ADB" home shortcut despite the setting screen showing it off.

### ✨ Enhancements

#### UI / UX  
- **Redesigned App Icon**: Added a "Plus" badge in the upper right of the app icon across the board. The Plus integrates directly into the original hexagon geometry.
- **Themed Icon Support**: Implemented a fully vector Material You monochrome icon, enabling the app icon (including the new Plus badge) to respond flawlessly to expressive theme color changes.
- **Authentic Samsung OneUI one-handed mode**: Content scales to 75% with bottom-center pivot anchor (matching Samsung's actual behavior) with smooth spring animation. Works on all devices.
- **Samsung OneUI Settings header**: LargeTopAppBar uses ExtraBold (W800) title at 28sp with −0.5sp letter-spacing and transparent container — matching OneUI 6/7 Settings exactly.
- **App search bar**: Modernized with Material 3 pill shape (28dp corner radius).
- Shell consent notification now shows the app package name instead of "cannot be identified" when PM lookup fails.

## [v13.6.0.r2239]

### Bug Fixes
- Power-save whitelist re-applied on each `bindApplication` retry.
- Watchdog scope clarified; RNDIS/Ethernet transport monitored.
- Binder delivery retried on frozen-app failure with actionable UI feedback.

## [v13.6.0.r2222]

### Bug Fixes  
- Shell caller now correctly identified; package name shown in consent notification.

## [v13.6.0 / r2215]

Initial public release of Shizuku+.
