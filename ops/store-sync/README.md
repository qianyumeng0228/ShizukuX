# Store 国内镜像同步

把 `shizukux-modules` / `shizukux-apps` 两个仓库的 catalog 与包镜像到腾讯云 COS，供 App 在国内网络无代理直连。

## COS 布局

```text
https://cos.shizukux.xyz/store/modules.json
https://cos.shizukux.xyz/store/community.json
https://cos.shizukux.xyz/store/apps.json
https://cos.shizukux.xyz/store/modules/<原始 zip 文件名>
https://cos.shizukux.xyz/store/apps/<原始 apk 文件名>
```

catalog 中的 `downloadUrl` 改写成 COS，原始 URL 保留为 `fallbackUrl`。App 端仍保留 GitHub / jsDelivr / gh-proxy 作为回退；即使读到旧 catalog，也会先按文件名映射到 COS 副本。

## 手动运行

```bash
python ops/store-sync/sync_store.py \
  --modules-dir ../shizukux-modules \
  --apps-dir ../shizukux-apps \
  --work-dir .store-sync-work \
  --no-upload          # 只下载、校验、生成 catalogs
```

上传使用 rclone（必须带 public-read，私有 ACL 会 403）：

```bash
python ops/store-sync/sync_store.py \
  --modules-dir ../shizukux-modules \
  --apps-dir ../shizukux-apps \
  --work-dir .store-sync-work \
  --uploader rclone \
  --rclone-remote cos:shizukux-updates-1442128143 \
  --upload
```

`--uploader coscmd` 仍保留为兼容路径，但需要额外给对象设置公共读 ACL；CI 默认使用 rclone。

## 自动同步

`.github/workflows/sync-store.yml` 每 6 小时运行一次，也支持手动 `workflow_dispatch`。它从仓库 secrets 读取 `COS_SECRET_ID` / `COS_SECRET_KEY` / `COS_BUCKET` / `COS_REGION`，生成临时 rclone 配置并上传。仓库 push 不会直接触发该 workflow，因此新模块最长有 6 小时延迟；需要立即生效时手动运行。
