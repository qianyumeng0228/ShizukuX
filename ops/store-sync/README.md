# Store 国内免费镜像同步

把 `shizukux-modules` / `shizukux-apps` 两个仓库的 catalog 与包镜像到 Cloudflare R2，供 App 在国内网络无代理直连。

R2 免费额度为 10 GB 存储、无出站流量费；当前商店内容约 13 MB。公共域名使用已有的 `https://cdn.shizukux.xyz`，不再使用收费的腾讯云 COS。

## R2 布局

```text
https://cdn.shizukux.xyz/store/modules.json
https://cdn.shizukux.xyz/store/community.json
https://cdn.shizukux.xyz/store/apps.json
https://cdn.shizukux.xyz/store/modules/<原始 zip 文件名>
https://cdn.shizukux.xyz/store/apps/<原始 apk 文件名>
```

catalog 中的 `downloadUrl` 改写成 R2，原始 URL 保留为 `fallbackUrl`。App 端仍保留 GitHub / jsDelivr / gh-proxy 作为回退；即使读到旧 catalog，也会先按文件名映射到 R2 副本。

## 手动运行

```bash
python ops/store-sync/sync_store.py \
  --modules-dir ../shizukux-modules \
  --apps-dir ../shizukux-apps \
  --work-dir .store-sync-work \
  --no-upload          # 只下载、校验、生成 catalogs
```

上传使用 AWS CLI 同步到 R2 的 `store/` 前缀，`--delete` 会清掉 R2 上已下架或改名的旧包：

```bash
aws s3 sync .store-sync-work/public "s3://<CF_R2_BUCKET>/store" \
  --delete \
  --acl public-read \
  --endpoint-url "https://<CF_R2_ACCOUNT_ID>.r2.cloudflarestorage.com"
```

`sync_store.py` 也保留了 rclone 直传路径：配置 `r2` remote 后传 `--rclone-remote r2:<bucket> --upload`。

## 自动同步

`.github/workflows/sync-store.yml` 每 6 小时运行一次，也支持手动 `workflow_dispatch`。它从仓库 secrets 读取 `CF_R2_ACCESS_KEY_ID` / `CF_R2_SECRET_ACCESS_KEY` / `CF_R2_BUCKET` / `CF_R2_ACCOUNT_ID`，用 AWS CLI 上传。工作流会遍历三个 catalog 的全部 `downloadUrl` 逐个校验，并在末尾输出 R2 全桶对象数与占用。仓库 push 不会直接触发该 workflow，因此新模块最长有 6 小时延迟；需要立即生效时手动运行。
