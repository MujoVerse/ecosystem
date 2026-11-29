# T2 自备资产适配模板

只想在游戏里看 T2 或播放舞蹈：安装展品包，按 F7 搜 Booster T2。这个模板给已经合法持有匹配导出文件的开发者，用于启用物理机器人。模板本身不能放入 mods。它包含团队的银灰外观、贴图和描述，不包含机器人动力学模型、步态和起身权重。

先安装同批 MinePilot wheel，在本目录运行 `python build.py /path/to/your/t2-export --out mujobots-t2-local.jar`。输入目录需要 `model/`、`profile.json`、`recovery-profile.json`、`walk.rvmlp`、`recovery-prone.rvmlp`、`recovery-supine.rvmlp`。每个相对路径和期望 SHA-256 见 `local-inputs.json`。模板只兼容该导出契约；任意 PT、XML 或同名文件均不能代替。速度和起身能力描述仅对应已匹配的原控制器。完成后只将本地产物加入匹配的 1.21.1 实例，再执行 `/mujobots spawn t2`。模板许可不授予第三方输入的再分发权。
