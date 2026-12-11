# Rush or Rot 第三方组件

Rush or Rot 自身代码版权归 LeifWebber 所有，以 [GNU LGPL v3（仅限第 3 版）](LICENSE)授权；LGPL 引用的 [GNU GPL v3](licenses/GPL-3.0.txt) 随附在仓库和模组 JAR 中。“Rush or Rot”名称和标识的使用方式见[品牌声明](TRADEMARK.md)。本文件记录本项目使用的第三方组件，这些组件保留各自的授权条件。

| 组件 | 版本 | 使用方式 | 上游与许可证 |
| --- | --- | --- | --- |
| Fantasy | `0.8.4+26.3` | 未修改的上游 JAR，嵌入模组 JAR 的 `META-INF/jars/` | [固定版本源代码](https://github.com/NucleoidMC/fantasy/tree/v0.8.4%2B26.3)，[LGPL v3](licenses/Fantasy-LGPL-3.0.txt)及其引用的 [GPL v3](licenses/GPL-3.0.txt) |
| fabric-permissions-api | `0.7.2` | 未修改的上游 JAR，嵌入模组 JAR 的 `META-INF/jars/` | [固定版本源代码](https://github.com/lucko/fabric-permissions-api/tree/v0.7.2)，[MIT](licenses/fabric-permissions-api-MIT.txt) |
| Gradle Wrapper | `9.6.0` | 仓库内启动脚本、Wrapper JAR；按校验值下载构建工具 | [Gradle 源代码](https://github.com/gradle/gradle/tree/v9.6.0)，[Apache 2.0](licenses/Gradle-Apache-2.0.txt) |
| Fabric Loader | `0.19.5` | 服务端外部依赖 | [源代码／Apache 2.0](https://github.com/FabricMC/fabric-loader) |
| Fabric API | `0.162.0+26.3` | 服务端外部依赖 | [源代码／Apache 2.0](https://github.com/FabricMC/fabric) |
| Fabric Loom | `1.17.21` | 仅构建依赖 | [源代码／MIT](https://github.com/FabricMC/fabric-loom) |
| JUnit | `5.14.0` | 仅测试依赖 | [源代码／EPL 2.0](https://github.com/junit-team/junit5) |
| SQLite JDBC | `3.53.4.0` | `persistence` 运行依赖，Loom 添加 Fabric 元数据后以独立 JAR 内嵌，保留原代码、原生库和许可证 | [上游](https://github.com/xerial/sqlite-jdbc)，[Apache 2.0](persistence/licenses/SQLite-jdbc-Apache-2.0.txt)、[Zentus BSD 2-Clause](persistence/licenses/SQLite-jdbc-Zentus-BSD-2-Clause.txt) |
| MCPFabric | `0.5.1+26.3`；MCP 源码 `f0acc37be526a7c38e52cf1337f3e60e570b4e9d` | 仅独立开发实例与本地 MCP 进程；JAR 未修改 | [固定源码／MIT](https://github.com/denfry/mcpfabric/tree/f0acc37be526a7c38e52cf1337f3e60e570b4e9d) |
| spark | `1.10.187-fabric` | 仅独立开发实例；JAR 未修改；本项目另有开发专用启动兼容 Mixin | [源代码／GPL v3](https://github.com/lucko/spark)，[Modrinth 固定版本](https://modrinth.com/mod/spark/version/e3hsPc1o) |
| MCP TypeScript SDK / Zod / TypeScript | `1.31.0` / `4.6.5` / `7.0.2` | MCPFabric 本地进程及其编译；由 pnpm 锁定，未嵌入 Rush or Rot JAR | [SDK／MIT](https://github.com/modelcontextprotocol/typescript-sdk)，[Zod／MIT](https://github.com/colinhacks/zod)，[TypeScript／Apache 2.0](https://github.com/microsoft/TypeScript) |

Fantasy 的嵌入项保持独立 JAR，不复制或改写其源代码；固定版本源码可从上表取得。构建脚本显式声明该依赖，开发者可以替换为兼容的修改版本并重新构建。正式分发前仍须完成全部依赖和分发材料审查。

Minecraft 客户端、服务端及 JDK 均只保存在忽略的本地测试目录／构建缓存中，不属于 Rush or Rot 发布内容；测试须遵守 Minecraft EULA。

`scripts/demo.py` 从 Fabric 官方 Meta 服务取得固定的 **Fabric Installer 1.1.2 服务端启动器**（[源码／Apache 2.0](https://github.com/FabricMC/fabric-installer/tree/1.1.2)），版本及 SHA-256 见 `scripts/demo.lock.json`。启动器、Fabric API、Rush or Rot 与许可证保存在忽略的 `.local/demo` 制品中；Minecraft 及运行库由上游启动器在实例目录下载，不打入 Rush or Rot JAR 或 Git。该本地演示入口不代表已完成分发审查。

Rush or Rot 的怪物外观实现为本项目代码，未嵌入 DisguiseLib、Polymer 或其他伪装库代码。

## 基础依赖探针

`probes/dependencies` 为独立、仅服务端的核查工程；SQLite JDBC 是比赛数据的运行依赖，SGui 仍仅在该探针工程。三个探针分别使用对应 Fabric API、Fantasy 和 SGui，直接版本在 [versions.json](probes/dependencies/versions.json)，依赖锁定与校验配置位于探针工程。

| 组件 | 锁定版本 | 使用方式与许可证 |
| --- | --- | --- |
| Fantasy | `0.8.0+26.1.2`／`0.8.3+26.2`／`0.8.4+26.3` | 未修改的独立 JAR 嵌入探针；原 JAR 保留 LGPL v3，探针附 GPL v3 |
| SGui | `2.0.0+26.1`／`2.1.0+26.2`／`2.2.1+26.3` | 未修改的独立 JAR 嵌入探针；[LGPL v3](probes/dependencies/licenses/SGui-LGPL-3.0.txt)、[源码](https://github.com/Patbox/sgui)；26.1 构建已在 26.1.2 基础探针中运行 |
| SQLite JDBC | `3.53.4.0`，三版相同 | Loom 添加 Fabric 加载元数据后嵌入，原代码／原生库／许可证条目字节保持不变；[Apache 2.0](probes/dependencies/licenses/SQLite-jdbc-Apache-2.0.txt)及保留的 [Zentus BSD 2-Clause](probes/dependencies/licenses/SQLite-jdbc-Zentus-BSD-2-Clause.txt)；[上游](https://github.com/xerial/sqlite-jdbc) |

许可证索引区分 POM／父 POM、原 JAR 中的文本／模组声明与固定上游源码快照。部分 Mojang 官方运行库没有在 POM／JAR 声明独立许可证，已明确记录这种情况；这些文件仅存在 Minecraft 构建缓存，未嵌入或随仓库分发。不将该记录当作这些组件可任意重新分发的授权。完整发布组合仍需审查。

## 本人主题皮肤资料

2026-11-03 起，本人外观改为按怪物形态区分的主题皮肤，取代原先固定的 MHF_Steve 描述。五条纹理描述保存于 `platforms/mc263/src/main/resources/rush_or_rot/monster-skins.json`，每条记录 [MineSkin](https://mineskin.org) 中的来源条目和纹理地址，属性值原样复制。僵尸、溺尸、流浪者、苦力怕的皮肤由公开图库用户上传，按与原版贴图的逐像素相似度及原版客户端的皮肤处理规则挑选。骷髅皮肤（标有 `generator` 的条目）由 `scripts/OwnerSkinGenerator.java` 从本机原版客户端 JAR 中的骷髅贴图生成，经 MineSkin 以不公开条目上传；生成的图片只写入忽略的 `.local/`，不提交。2026-11-27 起增加第六条 `creeper_charged`（带电的苦力怕玩家看到的自己），同样由该脚本从原版苦力怕贴图和带电光环贴图生成，以同样方式上传。同日增加 `husk`、`zombified_piglin`、`bogged`、`parched` 四条（怪物环境变种），也由该脚本分别从原版尸壳、僵尸猪灵、沼骸及其外层、焦骸贴图生成并以同样方式上传；其中尸壳的生成结果与 MineSkin 上已有的一条纹理逐像素相同，返回的是那条既有纹理的签名。2026-12-01 增加 `piglin`，只用来画女巫碎碎念里的猪灵头像，由该脚本从原版猪灵贴图生成并以同样方式上传。仓库中只有公开的纹理描述、来源与生成脚本，不打包任何图片、账户凭据或客户端代码；由原版客户端从 `textures.minecraft.net` 加载。本人的临时外观属性无签名，仅限本人的原版本地皮肤路径，真实认证 profile 和其他观察者的数据保持权威来源。不能据此宣称该皮肤图片可以任意重新分发。
