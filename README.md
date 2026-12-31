# 盒子装机助手（BoxAdbInstaller）

原生安卓 App（Kotlin，无 UI 框架依赖），装在手机上，通过无线 ADB
把手机里的 APK 一键安装到小米盒子。不用电脑、不用 U 盘、不经过任何服务器。

## 原理

小米盒子打开「ADB 调试」后会在局域网 5555 端口监听 ADB 服务。
本 App 用 [dadb](https://github.com/mobile-dev-inc/dadb) 库直接跟这个端口
说 ADB 协议（等价于电脑上的 `adb connect` + `adb install`）：

1. TCP 连接盒子 5555 端口，RSA 密钥授权（第一次电视弹窗点允许）
2. 用 ADB sync 协议把 APK 推送到盒子 `/data/local/tmp/`
3. 执行 `pm install -r -g` 安装，解析结果并翻译失败原因

## 功能

- 自动搜索局域网里开了 ADB 端口的设备（/24 网段扫描）
- 手动填 IP/端口，记住上次的
- 测试连接，显示盒子型号 / Android 版本 / CPU 架构
- 选择 APK（系统文件选择器），显示应用名、版本、包名、大小
- 推送进度 + 速度显示，可取消
- 覆盖安装 / 允许降级 / 安装后自动打开，三个开关
- 在文件管理器里点 APK 可选本 App 打开，直接装到盒子；也支持分享 APK 进来
- 安装失败原因翻成人话（签名不一致、架构不对、版本降级、空间不足等）
- ADB 命令：常用操作按钮（已安装应用点选卸载、盒子信息、存储空间、清理缓存、当前应用、重启盒子），也可手动输入任意命令；卸载/清数据/重启等危险命令先弹窗确认
- 日志可复制；崩溃日志写到 App 私有目录 `crash-latest.txt`

## 盒子上先做一次设置

1. 设置 → 账号与安全 → ADB 调试，打开
   （有的系统：设置 → 关于 → 连点版本号 7 次 → 开发者选项 → ADB/网络调试）
2. 允许安装未知来源应用，打开
3. 手机和盒子连同一个 Wi-Fi（不要用访客网络，AP 隔离会挡住）

第一次连接电视会弹「允许 USB 调试吗」，勾「一律允许」点允许，
以后就不用再点了。安装时电视若弹安装确认，用遥控器点允许。

## 构建

需要 JDK 17 + Android SDK（compileSdk 37 / minSdk 26）：

用 Android Studio 打开本目录直接运行，或命令行：

```bash
gradle assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

正式发布包用作者的签名密钥签名（密钥不在仓库里，GitHub Actions 从仓库
Secrets 读取）。自己克隆编译时没有密钥会自动退回 debug 签名，能正常构建，
但签名与正式发布包不同，安装时需先卸载正式版。

## 说明

- 只支持单个 APK 文件；.apks / .xapk 分包格式暂不支持。
- 盒子架构是 arm64-v8a，选 APK 时优先 arm64 或 universal 包。

## 许可证

本项目以 [GNU General Public License v3.0](LICENSE) 开源：
可以使用、修改和分发，但分发修改版时也必须以 GPL-3.0 开源。
第三方组件及其许可证见 [LICENSES.md](LICENSES.md)。
