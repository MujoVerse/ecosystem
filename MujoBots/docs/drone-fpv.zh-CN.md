# FPV 穿越机与稳拍

适用于 Minecraft Java 1.21.1 + Fabric、Fabric API、MujoCraft 和包含此功能的 MujoBots core。无人机实体和物理实验不需要 MinePilot；手飞、FPV 和稳拍由 MinePilot 提供。两种用法都不需要机器狗或人形机器人包。多人手飞时客户端和服务端都要装匹配的 MujoBots 和 MinePilot。

## 手飞和镜头

从创造物品栏「工具与实用物品」取 **FPV 穿越机套件**，或用 `/give @s mujobots:drone_kit`。生存模式可以用四块铜锭、四份红石和一支望远镜合成：望远镜在中央、铜锭在四角。右键平面放下飞机，然后瞄准飞机按 `R`、右键，或运行 `/minepilot drive`。停稳、退出后，潜行右键收回。

| 按键 | 行为 |
| --- | --- |
| `Space` / `Shift` | 辅助模式起飞、爬升 / 下降；Acro 模式增 / 减油门，松键保留油门 |
| `W A S D` | 辅助模式前后左右飞行，松键刹车悬停；Acro 模式控制俯仰与横滚角速度，松键不自平 |
| `←` / `→` | 偏航 |
| `V` | 地面视角 → FPV → 稳拍 → 地面视角。FPV 保留机身滚转和俯仰；稳拍只跟随机头方向，保持地平线水平 |
| `↑` / `↓` | 调镜头仰角；FPV 和稳拍分别记住设置（本次会话） |
| `B` | 起飞后切换辅助 / Acro。这与镜头模式独立 |
| `K` / `G` | 自动降落 / 退出驾驶并触发降落。也可用 `/minepilot leave` 退出 |
| `F1` / `F2` | 隐藏 HUD / 截图 |

飞手留在地面，镜头不移动玩家、不额外加载区块。一个飞手同时只能操控一台设备；从地面机器人换到飞机（或反过来）要先退出再接管。当前遥控半径上限 48 米，也受现有区块追踪限制。输入超时、离开范围或窗口失焦会释放控制并尝试就地降落；这不是自动返航。进入菜单会给飞控发中立输入，Acro 会退回辅助。切到 FPV 不会自动切到 Acro。

拍视频可用录屏软件，或在已有的 [ClientScript](scripted-capture.md) 中用带 `duration` 的 `film` 采集 MinePilot 当前镜头的无声 PNG 帧。飞行中不能让脚本路径接管镜头。本版没有游戏内一键录制，也没有实体遥控器摇杆输入。

## 物理实验

这是一套通用四旋翼刚体模型，不是对某个真机的标定。四个 MuJoCo site 各自沿机身轴施加推力和反扭矩，电机有一阶升速/减速、最大转速和平方推力，机身有角阻尼和分轴平方阻力，方块碰撞在同一个 MuJoCo 场景中求解。每步 2 ms；CSV 每五步采一次，即仿真时间 100 Hz。不含下洗、地效、桨叶损伤、电池、风或传感器噪声。

管理员可在隔离实验区运行：

```mcfunction
/mujobots drone spawn 0.5 80 0.5
/mujobots drone record @e[type=mujobots:drone,sort=nearest,limit=1] start
/mujobots drone motors @e[type=mujobots:drone,sort=nearest,limit=1] 0.65 0.65 0.65 0.65 40
/mujobots drone record @e[type=mujobots:drone,sort=nearest,limit=1] stop
```

`spawn` 坐标表示起落架下方的表面，需在已加载、无阻挡的位置。`motors` 的参数依次是左前、右前、右后、左后的**目标转速比例** `[0, 1]`，及脉冲时长（1–200 个游戏 tick）。此模式绕过飞控和自动悬停，脉冲结束后转速衰减、飞机自然落下；`disarm <drone>` 可提前结束。已被手动接管的飞机不会接受电机测试。

文件在存档的 `mujobots/drone/` 下，最多记录 6000 行，也会在飞机卸载时保存。CSV 每行是**积分前**状态及紧接着作用的电机转速、推力；绝对坐标是东、北、上，姿态是机身到世界的 WXYZ 四元数，角速度在机身坐标中（右、前、上）。同名 JSON 记录实际 profile、MuJoCo 版本和步长。用目标 UUID 代替最近实体选择器可以明确指定实验飞机。重新载入的飞机保留位姿与速度，电机关停，空中的飞机会下落。

需要标定时，可在服务端 `config/mujobots/drone.json` 放入完整参数并重启。以下是默认值；转速用 rad/s、时间用秒、惯量用 kg·m²。`yawMomentPerNewton` 为反扭矩/推力（N·m/N），`drag*` 为二次阻力系数，`angularDrag` 为线性角阻尼系数。配置错误会显式报错，不静默使用另一套参数。

```json
{
  "massKg": 0.85,
  "inertiaX": 0.014,
  "inertiaY": 0.016,
  "inertiaZ": 0.026,
  "maxRotorRadPerSec": 1040,
  "thrustCoefficient": 0.0000053,
  "yawMomentPerNewton": 0.017,
  "motorTimeConstantSec": 0.035,
  "dragX": 0.16,
  "dragY": 0.15,
  "dragZ": 0.24,
  "angularDrag": 0.006
}
```
