# Lap2Strava

个人自用 Android App：从国内版顽鹿运动（`onelap.cn`）拉取骑行记录 `.FIT` 文件，自动比对 Strava 历史记录并上传，支持后台定时增量同步。

## 下载安装

1. 打开本仓库的 [Actions](https://github.com/liuzhenyang14/lap2strava/actions) 页面。
2. 点击最新一次成功（绿色勾）的 **Build Android Release APK** 记录。
3. 滑到页面底部的 **Artifacts**，下载 **`Lap2Strava-release`**。
4. 解压得到 `app-release.apk`，传到手机直接安装即可（支持 Android 8.0+）。

> 如果之前通过调试版安装过，切换正式包提示签名冲突时，先卸载旧版再安装即可。

## 使用说明

1. **创建 Strava API 应用**：
   - 登录 Strava 网页端，进入 **Settings → My API Application** 创建应用。
   - **Authorization Callback Domain** 填写：`oauth`
   - 记下 **Client ID** 和 **Client Secret**。
2. **在 App 中配置账号**：
   - 打开 App 进入 **「设置」** 页，填写顽鹿运动账号密码，以及 Strava 的 `Client ID` / `Client Secret`（顽鹿接口签名 Key 已内置默认值）。
   - 点击 **「保存设置」**，再点击 **「授权 Strava」** 在浏览器中同意授权后自动跳回 App。
3. **拉取与同步**：
   - 切回 **「同步」** 页点击 **「拉取并比对」**，自动标出哪些记录在 Strava 中已有、哪些未上传。
   - 可打开 **「只看 Strava 未上传的记录」** 开关筛选，点击单条 **「上传 Strava」**；也可在设置页开启 **「后台自动同步」**（每小时有网时自动增量同步）。
