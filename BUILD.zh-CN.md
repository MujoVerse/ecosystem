# 构建 MujoVerse 生态 RC1

四个模块保持同级。需要 JDK 21、CMake、C++17、Rust/Cargo、Python 3.12 和 uv。用 `uv venv` 创建环境，安装 `MujoCraft/requirements-build.txt`，设置 `JAVA_HOME`、`MUJOCRAFT_PYTHON` 并激活虚拟环境。MineArena 需要 `https://github.com/RoboCup-HumanoidSoccerLeague/GameController` 提交 `64ce6bb2129893aa2eb9c14c278f93b987eab3ac`，用 `GAMECONTROLLER_SOURCE` 指向该 Git checkout。

在 `MinePilot/` 下运行：

```sh
bash gradlew :remapJar :mujocraft:remapJar :mujobots:remapJar :minearena:remapJar :mujobots:packJars -Pmujobots.packs=none
```

四个 `build/libs/` 共十个 1.21.1 发行 JAR。公开内容输入随本仓提供，不需私有 HF 镜像。单包按 `MujoBots/gradle/robot-packs.gradle` 的任务构建，如 `:mujobots:k1PackJar`。从根目录用 `uv build MinePilot/python` 构建 SDK。`extensions/template-pack` 是最小展品示例；用 `minepilot pack build extensions/template-pack -o demo.jar --ci`。T2 的自备资产适配器独立于上述构建，详见其 README。VS2 独立使用 1.20.1，须按 `MujoCraft/compat/vs2/README.md` 准备锁定的依赖。

可选运控博物馆、生成展馆数据包及精装依赖分别见 `MujoCraft/museum/README.md` 与 `MujoBots/museum/README.md`。`MinePilot/examples/champion` 带固定 MIT 足球 agent 示例。
