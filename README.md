![怪猎速通（Rush or Rot）——僵尸手持追迹罗盘，追赶在夕阳下奔跑的玩家](docs/assets/rush-or-rot-banner-zh-v2.webp)

# Rush or Rot：怪猎速通

Rush or Rot（怪猎速通）是面向原版客户端的多人速通挑战模组。主要特性如下：  

## 亡灵追猎

死亡后的玩家可以化身不同种类的原版怪物追猎人类玩家，并通过击杀人类获得复生的资格。

每一种怪物都有独属于自己独特能力！

体验一下成为一只 ～～平平无奇～～（并非）的 MC 僵尸是什么感觉！  

## 怪物商店和击杀奖励

精心打磨了一套针对怪物玩家的奖励系统，来帮助怪物玩家获得不同程度的增强和应对人类的策略！

同时，怪物玩家的掉落物也经过精心设计，
以此让人类玩家在速通过程中更轻易的享受到附魔的乐趣！

## 榜单和荣誉

模组会统计每一轮的获胜玩家名单和耗时，并在下一轮中给予历届获胜玩家不同等级的荣誉反馈。  

快来竞争成为服务器里史上最快速通之王吧！  

## 手动或用 AI 建设自己的大厅（大厅工坊）

模组里的准备大厅完全面向社区分发设计！

服主可以根据需要在游戏里自己搭建，打包成一个 `.rorlobby` 文件分享给别的服主。也可以直接下载安装别人的营地地图。详见 [大厅工坊](docs/大厅工坊.md)。  

另外，本项目还内置一个基于 genmc 的用于生成功能完备的大厅地图的 skill，能直接让 AI 产出符合要求的大厅包。本模组内置的几个大厅包几乎都由 AI 产出。  

## 本地测试服

需要 Java 25。在仓库根目录运行一条命令，就会从当前源码构建模组，并在 `test-server/<实例名>/` 里启动一个已装好 Rush or Rot、Fabric API 和服务端录像模组的 26.3 服务端。

```bash
./test-server.sh                     # macOS / Linux / WSL
test-server.cmd                      # Windows（参数相同）
```

常用参数（`--help` 查看全部）：

| 参数 | 作用 |
| --- | --- |
| `--reset world` | 只删除存档，保留配置、白名单、OP 和 mods |
| `--reset all` | 实例恢复为全新状态，只保留已下载的原版服务端、依赖库和录像，不会重新下载 |
| | 两种重置都默认保留[大厅工坊](docs/大厅工坊.md)里的草稿和导入文件夹，自动放回新存档 |
| `--drop-drafts` | 配合 `--reset` 使用，工坊草稿和导入文件夹也一起删掉 |
| `--instance NAME` | 使用另一个独立实例，默认 `default` |
| `--port` / `--seed` / `--memory` | 端口（默认 25565）、新存档种子（默认 `3leaves`）、最大内存（默认 2G） |
| `--offline` / `--online` | 关闭／开启正版验证 |
| `--no-competition` | 关闭比赛运行时 |
| `--no-build` | 不重新构建，直接启动 |

除 `--reset`、`--drop-drafts` 和 `--no-build` 外，其余参数会记在实例的 `server.properties` 和 `launch.properties` 里，之后不用重复传。每次启动时只替换 `mods/` 里的 Rush or Rot、Fabric API 和录像模组，你自己放进去的其他模组会保留。控制台输入 `stop` 即可正常保存并退出。

新实例和 `--reset all` 使用 [默认服务端配置](gradle/test-server.properties)：困难难度、固定种子 `3leaves`、正版验证开启、白名单关闭、关闭出生点保护、空服 60 秒后暂停，以及三葉Leaves 的彩色服务器介绍。管理密钥由 Minecraft 为各实例独立生成。已有实例的配置会保留，`--reset world` 也不会重新套用默认配置；命令行参数优先于默认值。

测试服自带服务端录像模组 [ServerReplay](https://modrinth.com/mod/server-replay)（版本锁定在 [gradle/test-server-mods.lock.json](gradle/test-server-mods.lock.json)）：玩家进服就自动给每人录一份 Flashback 格式的录像，玩家不需要装任何东西。录像在实例的 `recordings/` 下，用装了 [Flashback](https://modrinth.com/mod/flashback) 的客户端打开回看、运镜和导出。实例里还没有录像配置时（新实例、`--reset all` 后，或已有实例第一次装上录像模组）会写入 [推荐的录像配置](gradle/test-server-config/server-replay/config.json)，已经存在的配置不会被覆盖。录像会一直累积，需要时手动清理。
