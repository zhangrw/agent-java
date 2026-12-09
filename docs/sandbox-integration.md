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

## 通用 YML 配置

以下字段已实际绑定，可直接修改 `application.yml`：

```yaml
agent:
  shell-enabled: false
  execution:
    mode: local                 # local | sandbox
    command-timeout: 30s         # local/sandbox 均适用
    max-output-bytes: 100000
    sandbox:
      provider: cubesandbox
      endpoint: ${SANDBOX_ENDPOINT:http://127.0.0.1:3000}
      api-key: ${SANDBOX_API_KEY:}
      environment: ${SANDBOX_ENVIRONMENT:}
      workspace-root: /workspace
      ttl: 10m
      request-timeout: 30s
      max-transfer-bytes: 67108864
      cpu: 1
      memory-mib: 1024
      env: {}
      providers:
        cubesandbox:
          data-plane-url: ${CUBE_DATA_PLANE_URL:}
          domain: cube.app
          scheme: https
          user: root
```

`endpoint`、`api-key`、`environment` 等参数属于通用协议；CubeSandbox 将 environment 映射为 templateID，将 memory-mib 映射为 memory，将 cpu 映射为 cpu。后续 OpenSandbox 适配器负责将同一语义映射到自己的 image/template 创建参数，不得让它依赖 CubeSandbox 配置。

`data-plane-url` 是 CubeSandbox 路由特有参数，可包含 `{sandboxId}`、`{port}`、`{domain}`。路径路由示例：`http://your-cube-proxy/sandbox/{sandboxId}/{port}`。为空时使用 `scheme://49983-<sandboxId>.<domain>`，domain 优先采用创建响应中的值；该方式需要正确的 DNS/TLS 和代理路由。不要将 WebUI 地址误填为数据面地址。

API Key 只发往管理接口；数据接口分别使用响应中的 envdAccessToken 和 trafficAccessToken。实例状态和快照描述不序列化这些令牌。

本地启动不校验沙箱的 environment/endpoint，不创建实例。选择 sandbox 时会校验通用字段、厂商字段及注册的适配器，连接则延迟到实际 Agent 执行时。无适配器的 `provider: opensandbox` 会拒绝启动，不会伪装支持或回退本地。

## 生命周期与持久化

1. 根据 userId / sessionId 隔离工作目录、Agent JSON 状态和快照目录。
2. Agent 执行时通过所选适配器创建一个有正 TTL 的新沙箱。
3. 从本地 tar 快照恢复工作文件，并投影 AGENTS.md、skills、subagents、knowledge 和 .skills-cache。
4. Harness 的文件和命令工具通过同一个 SandboxSession 在远端执行。Skill Markdown 可由原有仓库加载，其脚本执行使用远端环境。
5. 执行结束（包括待审批暂停）保存工作区 tar 快照，删除拥有的沙箱实例；后续审批/对话创建新实例并恢复文件。
6. 关闭实例时取消该实例未完成的 HTTP 调用；删除失败由日志和 SSE 报告，平台 TTL 提供最终回收上限。

这是一种跨厂商可移植的“文件工作区持久化”语义，不等同于 VM 内存快照。Python 内存变量、后台服务、浏览器内存状态不跨轮保留。第一期不暴露 pause/resume、clone/rollback 等供应商特有能力；后续可通过额外能力接口扩展，无需要求所有适配器实现。

快照与 Agent 状态保存在 `.agent-data/<user>/<session>/` 内，快照默认最大 64 MiB。快照或清理失败即使被 SDK 生命周期层记录后吞掉，桥接层仍会在执行资源关闭时检查并返回 SSE ERROR，避免将未成功保存的任务报告为 DONE。命令和文件传输分别受命令超时、请求超时与大小限制约束。

配置选项在应用启动时绑定，切换运行模式或厂商需要重启。任意本地工作文件不会自动迁移到远端；自动投影只覆盖上述上下文/Skill 目录，业务文件应通过上传或专门的制品流转提供。切换后端验证时建议使用新会话。

## MCP 与执行边界

Java Web 服务、模型调用、权限审批、会话存储仍在应用进程。CubeSandbox 承载文件系统、Shell 和 Skill 脚本；calculate/current_time 这类 Java 业务函数仍在应用进程。切换沙箱后端不是把整个 Spring Boot JVM 搬入虚拟机。

本地模式支持现有 stdio、HTTP、SSE MCP。沙箱模式第一期支持远程 HTTP/SSE MCP，并明确拒绝 stdio：旧 SDK 的 stdio 默认在主机启动进程，不能悄悄绕开沙箱。若需要沙箱内 stdio，后续应实现双向通道适配，或将其作为沙箱内 MCP Gateway 的 HTTP 端点接入；不要使用宿主机进程作为降级路径。远程 MCP 服务本身由其部署环境决定隔离边界。

`agent.shell-enabled` 决定是否向模型暴露 Shell 工具，与 local/sandbox 是两个独立开关。沙箱内部的文件操作和工作区初始化仍会调用远端命令，但不会在主机执行。

## 配置迁移

推荐主配置：

```yaml
agent:
  tools:
    mcp-servers:
      remote:
        transport: http
        url: ${MCP_URL:http://127.0.0.1:3001/mcp}
        timeout: 30s
        enable-tools: [read_file]
```

兼容入口：`AGENT_TOOLS_CONFIG=config/tools.example.yml` 或指向旧 JSON。外部文件使用 SDK 根键 `mcpServers` / `enableTools`，时长推荐 ISO-8601（如 PT30S）；主 YML 使用 Spring Boot 风格并支持 30s。外部文件整体替代主配置的 tools，不做隐式合并；文件不存在报错。主 YML 支持 Spring 环境变量、Profile 和启动期绑定，外部文件只按 SDK 格式读取，不解析 `${...}`。

## 扩展 OpenSandbox

OpenSandbox 已提供 JVM SDK，但本期没有引入或声称完成 OpenSandbox 实现。参考 [官方 JVM SDK](https://open-sandbox.ai/sdks/kotlin)。后续步骤：

1. 新增 execution/opensandbox 包，实现 SandboxProvider，id 返回 opensandbox。
2. 用其官方 SDK 适配创建、命令结果、文件上传下载和销毁；通用层保持无供应商 SDK 类型。
3. 特有参数绑定到 `agent.execution.sandbox.providers.opensandbox`，不修改 CubeSandbox 适配器。
4. 注册 Bean，配置 provider=opensandbox，并运行相同的 SPI 契约与 Harness 测试。
5. 若要支持内存快照、暂停恢复，增加可选能力接口及明确的能力校验，避免用空实现假装支持。

## 验证与部署边界

测试覆盖原有本地 Harness、stdio MCP、YAML/JSON 配置兼容、YML 绑定、未知厂商/非法配置、真实 Java Cube HTTP 适配器、Connect 帧、输出限制、二进制文件、工作区投影、快照恢复、审批后远端 Shell 执行、失败清理和 SSE 错误传播。

Cube 测试使用协议兼容本地桩，未实际部署或连接 KVM/CubeSandbox 集群。上线前需要用目标版本的 CubeAPI、CubeProxy、envd 和预构建模板做真实环境验证。当前会话并发锁和状态目录仍为单进程/本机；多副本需补共享存储与分布式锁。
