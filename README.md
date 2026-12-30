# FlowCam · 流影相机

一款离线运行的 Android 拍立得相机。下拉屏幕顶部的胶囊，展开腰平取景器，选好胶片风格后按下快门。相纸会从取景器下方滑出，影像随显影过程逐渐清晰。

[下载 v1.0.0-fix7 APK](https://github.com/Bruin021126/FlowCam/releases/download/v1.0.0-fix7/FlowCam-v1.0.0-fix7-debug.apk) · [查看所有版本](https://github.com/Bruin021126/FlowCam/releases)

## 应用效果

| 取景与调色 | 拍立得相册 | 照片墙 |
| :---: | :---: | :---: |
| ![相机授权前的取景器、快门与二维调色面板](docs/screenshots/portrait-finder.png) | ![不同画幅的相纸网格](docs/screenshots/portrait-grid.png) | ![带胶带装饰的散落式照片墙](docs/screenshots/portrait-wall.png) |

以上为开发阶段的界面渲染图。取景器显示首次授权提示，相册和照片墙使用色块样片展示布局。

<details>
<summary>展开查看 12 款胶片滤镜对比</summary>

同一张合成测试图经过不同滤镜处理，可以对比天空、草地、肤色和灰阶的变化。

![从原片到拍立得的 12 款滤镜对比](docs/screenshots/filter-comparison-12.png)

</details>

## 安装与首次拍摄

适用于 Android 12 及以上。当前发布的是 **Debug 测试版**，包名为 `com.flowcam.camera`，约 63 MiB。请在手机上下载 APK，按系统提示安装。

1. 轻点或下拉胶囊，首次使用时授予相机权限。上滑收起取景器，长按收起的胶囊打开设置。
2. 横向滑动取景框切换画幅，轻点画面对焦，双指缩放。可用倍率、闪光灯和曝光控制取决于设备。
3. 从 12 款滤镜中选择一种，拖动调色面板上的白点调整色温和饱和度，用左侧滑条控制滤镜强度。
4. 按下橙色快门，等待相纸显影或跳过动画。默认显影时间为 3 秒，可在设置中调整。

## 相纸与相册

- **相纸编辑**　提供 8 种相纸，可调整边框、日期、文字和签名，翻到背面添加备注。
- **保存与分享**　默认保存带相框的照片。可在设置中选择同时保存原图和滤镜照片。
- **照片整理**　支持收藏、批量编辑、横屏 Cover Flow 浏览和互动照片墙。

在相册详情中编辑并保存会更新系统相册里的相纸成品。若要保留旧版，请先备份。重新绘制相纸需要应用私有目录中的无框底片，清理底片或卸载应用前请先导出需要的照片。

## 权限与兼容性

拍摄和图像处理均在设备上完成。通知权限用于在后台显示显影进度，拒绝后仍可拍照。取景胶囊由应用绘制，锁屏或状态栏能否显示实时进度由系统决定。

OPPO Find X9 的镜头开放范围、预览帧率和 ColorOS 通知表现仍需真机验证。

## 从源码构建

准备 JDK 21 和 Android SDK Platform 36。用 Android Studio 打开仓库根目录，或配置好 `JAVA_HOME` 和 `ANDROID_HOME` 后运行以下命令。首次构建需要联网下载依赖。

```powershell
# Windows
.\gradlew.bat :app:assembleDebug testDebugUnitTest
```

```bash
# macOS / Linux
./gradlew :app:assembleDebug testDebugUnitTest
```

构建产物位于 `app/build/outputs/apk/debug/app-debug.apk`。本地构建使用本机调试签名，签名不同的安装包无法直接覆盖安装。

| 目录 | 内容 |
| --- | --- |
| `app/` | 应用入口、导航和依赖组装 |
| `core/` | CameraX 与 Camera2、OpenGL ES 3.0 渲染、动画、Room 和 DataStore |
| `feature/` | 拍摄、滤镜、相纸、相册、Cover Flow、照片墙和设置 |
| [gradle/libs.versions.toml](gradle/libs.versions.toml) | 插件和依赖版本 |

## 安装包校验

`FlowCam-v1.0.0-fix7-debug.apk` 的 SHA-256 为

```text
EF398B4367404D134F4D70ABA03415B25C7C02905EDF64121254AFA076D3E5AF
```
