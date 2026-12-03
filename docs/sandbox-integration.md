# 可选沙箱执行与适配器集成方案

## 当前配置格式与调整

Spring Boot 主配置原本就是 `src/main/resources/application.yml`，无需将它从其他格式转换。原 `config/tools.json` 是 AgentScope MCP/工具扩展配置，与主配置不是同一层。此次改造将运行模式、通用沙箱参数、厂商参数及 MCP 主配置统一接入 Spring Boot YML，保留外部 JSON/YAML 兼容入口。

- `application.yml`：Spring Boot、模型、工具、执行模式和沙箱配置。
- `config/application-sandbox.yml`：在仓库目录使用 sandbox profile 的示例。
- `config/tools.example.yml`：可选的外部 SDK 格式工具配置；显式 `AGENT_TOOLS_CONFIG` 指向后才生效。
- `config/tools.json` / `tools.example.json`：兼容旧配置，不再默认加载。
- `SKILL.md`、`AGENTS.md`：Agent 内容资源，保留 Markdown。
- `pom.xml`：Maven 构建文件，保留 XML。

## CubeSandbox 分析与实现选择

腾讯 CubeSandbox 将生命周期管理与沙箱数据访问分开：CubeAPI 管理创建/删除，envd 处理命令及文件，CubeProxy 路由数据访问。仅设置管理 API 地址无法保证命令或文件通道可达。本实现依据 v0.9.1 官方 SDK 协议实现 Java 适配器，管理面使用 REST，命令使用 Connect/JSON 流，文件使用原生 HTTP 传输，不引入 Python/Node sidecar。

CubeSandbox 是独立部署的基础设施。应用的 JDK 25 无需具备 KVM，但 CubeSandbox 计算节点需要满足其部署要求。模板应提供 Bash、tar、常用 Unix 工具、Python 3（供文件工具使用）；需要编译 Java 时在模板中准备 JDK 25 和 Maven。模板资源由部署者维护，应用的 environment 字段引用已有模板。

参考：[官方架构](https://github.com/TencentCloud/CubeSandbox/blob/master/docs/architecture/overview.md)、[v0.9.1 SDK](https://github.com/TencentCloud/CubeSandbox/tree/v0.9.1/sdk/node/src)、[部署文档](https://github.com/TencentCloud/CubeSandbox/tree/master/docs/guide)。

## 适配器架构

```mermaid
flowchart TD
    A[application.yml] --> B[ExecutionBackendFactory]
    B -->|local| C[LocalFilesystemSpec]
    B -->|sandbox| D[AdapterFilesystemSpec]
    D --> E[SandboxProvider / SandboxSession SPI]
    E --> F[CubeSandboxProvider]
    E -. future .-> G[OpenSandboxProvider]
    F --> H[CubeAPI / CubeProxy / envd]
    C --> I[HarnessAgent]
    D --> I
    I --> J[SSE / 权限审批 / Skill / 会话状态]
```

| 层 | 实现与职责 |
| --- | --- |
| 通用配置 | ExecutionProperties：mode、超时、输出限制、endpoint、凭据、environment、工作目录、TTL、资源、环境变量 |
| 选择与注册 | ExecutionBackendFactory：按 provider ID 选择 Spring Bean，重复/未知 ID 报错，local 模式不连接沙箱 |
| AgentScope 桥接 | AdapterFilesystemSpec：统一接入 SandboxClient / Sandbox、工作区投影、tar 快照、文件与执行结果转换 |
| 通用厂商接口 | SandboxProvider 创建沙箱；SandboxSession 执行命令、上传、下载、释放实例 |
| CubeSandbox 适配器 | CubeSandboxProvider / CubeSandboxProperties：管理 REST、数据面路由、令牌、Connect 帧、文件接口 |

厂商代码不依赖 AgentScope 类型。AgentFactory 不判断 cubesandbox/opensandbox，只向执行工厂申请后端。未来新增适配器只需实现同一 SPI、注册 Spring Bean，并在自己的 `providers.<name>` 下绑定特有参数。provider 是字符串注册键，不是写死供应商枚举。
