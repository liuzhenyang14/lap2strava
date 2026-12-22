# Lap2Strava (Android)

个人自用 Android App：从国内版顽鹿运动 (`www.onelap.cn`) 登录并拉取骑行记录 `.FIT` 文件，通过 Strava API v3 上传并支持 `WorkManager` 后台定时同步。

## 使用前准备（Strava API 应用）
1. 登录 Strava 网页版，打开 **Settings → My API Application** 创建应用。
2. `Authorization Callback Domain` 填写：`oauth`
   - App 回调地址为 `onelapsync://oauth/callback`
3. 记下 **Client ID** 和 **Client Secret**。

## 打包 APK（二选一）
### 方式 A：Android Studio 本地编译
用 Android Studio 打开 `android-app` 目录，等待 Gradle 同步完成后直接点击 Run 或 **Build → Build APK(s)**。

### 方式 B：GitHub Actions 云端编译（无需本地装 Android Studio）
把 `android-app` 目录推送到你的 GitHub 私有仓库，Actions 会自动执行 `.github/workflows/build-apk.yml`，完成后在 Artifacts 里下载 `app-debug.apk` 安装到手机。

## 后续可按需增强
- **确认顽鹿活动列表接口**：`OnelapClient.kt` 中已适配两种常见响应结构（`data.days.*.info` 与 `data.list/items/records`）；如果拉取时提示“响应结构未识别”，按实际返回字段微调解析即可。
- **GPS 纠偏**：如果上传 Strava 后地图轨迹偏移，可在下载 `.FIT` 后增加 GCJ-02 → WGS-84 坐标转换。
