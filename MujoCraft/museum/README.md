# RoboMuseum · G1 运控博物馆

独立可选的 Minecraft 1.21.1 Fabric 模组。先装同批十个模组及 Fabric API，再加 `robomuseum-0.1.0.jar`。在**单独的新创造世界**打开命令，执行 `/museum build`（会改写原点附近地形），再 `/museum home`。不要在已经有建筑、FPV 航线或 MujoVerse Museum 的存档里建馆。

`/museum play 1` 至 `4` 对照挥手、蹲起、转身和行走转挥手；八段回放共 544 帧，保存的是 30 个刚体的位姿。`/museum live` 开启一台实时 G1，`/museum walk` 慢走，`/museum remove` 收起。回放不需要运行策略，实时 G1 使用已安装的公开 SONIC 包。

在本目录用 `../gradlew -p . remapJar -Pmujobots.packs=none` 构建。原始动作和模型署名见 [G1 NOTICE](../../MujoBots/packs/g1/NOTICE) 与随包 manifest。
