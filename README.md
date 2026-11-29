# MujoVerse · Minecraft 里的机器人实验场

在 Minecraft Java 里驾驶四足机器人、切换人形机器人的步态、开一场足球赛，或飞过 FPV 赛道。这里是 1.21.1 生态发行版的公开源代码。

**[下载整合包（十个模组、两个存档）](https://github.com/MujoVerse/ecosystem/releases/download/v1.21.1-rc.1/MujoVerse-Ecosystem-1.21.1-rc.1.mrpack)** · [所有独立附件及校验值](https://github.com/MujoVerse/ecosystem/releases/tag/v1.21.1-rc.1) · [中文安装指南](https://mujoverse.github.io/guide/install/) · [English guide](https://mujoverse.github.io/en/guide/install/)

把 `.mrpack` 导入 Modrinth App 或 Prism Launcher 的**新实例**。Minecraft Java 1.21.1、Java 21、Fabric Loader 0.16.10；首次启动需联网获取游戏、加载器和 Fabric API。打开 `MujoVerse Museum` 参观，或选 `MujoVerse FPV Airfield` 练飞。手装请用 `MujoVerse-Ecosystem-mods.zip`，将十个 JAR 与 Fabric API `0.116.17+1.21.1` 放在同一实例的 `mods/`。多人服的馆内按钮需要 `enable-command-block=true`。

| 想做什么 | 入口 |
|---|---|
| 生成机器人 | 创造模式开启命令，`/mujobots spawn unitree_go1`、`booster_k1`、`booster_t1` 或 `g1`。K1/T1 默认 B-Human，生成时追加 `motion official` 切到 Booster 公开步态。|
| 展示与驾驶 | 按 F7 打开 34 件展品的图鉴，包括 T2 舞蹈；对实时机器人使用遥控器，或用 MinePilot 驾驶、读取关节和深度观测。|
| 足球、飞行和物理实验 | MineArena 搭建球场并接入 GameController；MujoBots 提供 FPV 穿越机；MujoCraft 提供布娃娃、装配杖与物理锤。[足球](https://mujoverse.github.io/guide/football/) · [飞行](https://mujoverse.github.io/guide/fpv/) |
| 记录与二次开发 | `/mujobots record start`、`/mujobots record stop` 保存轨迹。用 [MinePilot Python SDK](MinePilot/python) 接管机器人，用[模板](extensions/template-pack) 制作可安装的包。|
| 单独建馆 | [RoboMuseum](MujoCraft/museum) 在新世界重放 G1 人形动作；[建筑生成数据包](MujoBots/museum) 可重建另一座机器人展馆。|
| 船体物理 | [VS2 实验](MujoCraft/compat/vs2) 使用**独立 1.20.1 实例**，不装进主线整合包。|

**精装博物馆：** [下载独立 Deluxe 整合包](https://github.com/MujoVerse/ecosystem/releases/download/v1.21.1-rc.1/MujoVerse-Museum-Deluxe-1.21.1-rc.1.mrpack)。以普通馆为底，额外布置家具、灯具和窗框；第三方模组和光影由启动器按锁定地址下载。

**教学视频：**[85 秒生态玩法](https://github.com/MujoVerse/ecosystem/releases/download/v1.21.1-rc.1/MujoVerse-Ecosystem-Guide.zh-CN.mp4) · [96 秒 Go1 入门](https://github.com/MujoVerse/ecosystem/releases/download/v1.21.1-rc.1/MujoVerse-Go1-Guide.zh-CN.mp4)。两片提供独立中文字幕；两片按十模组整合包校订。实拍画面，中文旁白使用 Fish Audio 社区音色「曼波」（上传者：168931532）（s2.1-pro-free）。[官网在线播放](https://mujoverse.github.io/guide/videos/)

**内容与许可。** 四个核心模块、模板和各包的源码与许可证分别位于对应目录。T2 展品可以直接使用。实时 T2 仅提供[自备资产适配器](extensions/T2-local-adapter)，需自行合法持有匹配输入。本批不分发组内私有策略或 T2 固件权重。第三方素材并非统一 Apache 许可，详情见各包内 `NOTICE`、许可与 `provenance.json`。

This product includes software developed by B-Human (http://www.b-human.de). 在 RoboCup 比赛中使用其组件须遵守包内 `BHUMAN-LICENSE` 的比赛与署名条款。G1 SONIC weights: Licensed by NVIDIA Corporation under the NVIDIA Open Model License. [G1 署名与来源](MujoBots/packs/g1/NOTICE) · [构建说明](BUILD.zh-CN.md)。
