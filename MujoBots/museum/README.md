# 机器人展馆建筑生成器

玩家可直接打开整合包内的 MujoVerse Museum 存档。以下工具用于从头建另一座馆。仅在**单独的新世界**执行：生成器会重建原点附近区域；不要和 RoboMuseum 或已有建筑混用。命令需要管理员权限，专用服还要启用命令方块。

基础数据包 ZIP 可原样放入新世界的 `datapacks/`，`/reload` 后运行 `/execute in minecraft:overworld run forceload add -60 -136 60 28`、`/function museum:build`，然后 `/forceload remove -60 -136 60 28`。生成器以 y=64 为地面，入口在 `0 65 22`。Deluxe 是可选装饰层：依据 `deluxe/modrinth-lock.json`（独立 Deluxe 数据包 ZIP 内位于根目录 `modrinth-lock.json`） 准备装饰依赖（不要重复安装 Fabric API）、再安装 Deluxe 数据包并在同一已建馆世界运行 `/function museum:deluxe`。发行页也提供已建好的 Deluxe 整合包。本批在专用服生成并检查了保存后的装饰方块；未复测客户端光影效果。

从 `MujoBots` 源码目录重新生成（输出目录须为新目录或空目录）：

```sh
python3 museum/builder/build_museum.py --exhibits packs/exhibits/assets/mujobots/exhibits --out /path/to/new/museum
python3 museum/builder/deluxe.py --out /path/to/new/deluxe
```
