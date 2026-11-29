# MujoCraft × Valkyrien Skies 2（实验模块）

独立的 Minecraft Java 1.20.1 / Fabric Loader 0.17.2 实例。不要放进 1.21.1 生态实例。安装 `versions.lock.json` 所列非 testing_only 的依赖；其下载链接和 SHA-512 均在锁中。本模块将 MuJoCo 物体和 VS2 船体的接触冲量传给对方，包含接触探针、物理锤、转盘、跷跷板和冰橇演示。没有在船上驱动机器人的功能。

设置 `JAVA_HOME` 为 JDK 21；在本目录运行 `python3 scripts/setup-runtime.py --download-only`，再运行 `./gradlew remapJar test`。成品为 `build/libs/mujocraft-vs-0.1.1-rc.1.jar`，自带三平台 JNI 库。开新世界后用 `/mujocraft_vs demo` 搭演示场，在已装配的船上使用接触探针生成金块，潜行使用可清空。用 `/mujocraft_vs clear` 清空已加载船体上的探针物体。

旧构建曾做完整客户端与服务端船体演示；本次 RC 的验证范围见发行说明。

`scripts/launch-client.py` 是 macOS 专用开发启动脚本；正式安装使用普通 Fabric 启动器。
