# AgentScope Harness Web

[English](README.md) · 简体中文

基于 AgentScope Harness 的 Java 和 React 智能体工作台。可以在浏览器里按会话排队发送指令，通过 SSE 实时查看回复和工具执行，并审批待执行的工具调用。Spring Boot 后端支持按指令选择模型和 Skill、接入 MCP 工具，以及在本地或 CubeSandbox 中执行任务。

[![GitHub Star 数](https://img.shields.io/github/stars/zhangrw/agent-java?style=flat&label=Stars)](https://github.com/zhangrw/agent-java/stargazers)

[路线图](ROADMAP.zh-CN.md) · [沙箱集成与适配器扩展](docs/sandbox-integration.md) · [可选 Nacos Agent 注册](docs/nacos-integration.md)

## 技术栈与整体实现

| 层 | 技术 | 职责 |
| --- | --- | --- |
| 前端 | React 19、Ant Design 6、Ant Design X 2、Vite 7 | 会话、输入工具栏、流式回复和审批 |
| 接口 | Spring Boot 4.2.1、WebFlux、Reactor、SSE | 鉴权、会话队列、执行状态推送 |
| Agent | JDK 25、AgentScope Java 2.0.5 | Harness、模型、工具、Skill、记忆与子 Agent |
| 执行 | 本地文件系统或 CubeSandbox 适配器 | 工作区、命令与文件工具 |
| 构建 | Maven 3.9+、Node.js 22.12+ 或 24、npm | 后端可运行 JAR、前端静态资源 |

```mermaid
flowchart LR
    UI["React 工作台"] -->|"POST /api/workbench · SSE"| WEB["Spring WebFlux"]
    WEB --> QUEUE["按会话串行执行"]
    QUEUE --> H["AgentScope Harness"]
    H --> MODEL["OpenAI 兼容模型"]
    H --> TOOLS["Java 工具 / MCP / Skill"]
    H --> EXEC["本地工作区或 CubeSandbox"]
    H --> STATE["会话状态和工作区"]
    WEB -->|"状态快照与流式内容"| UI
```

每条指令入队时记录所选模型、Skill 与推理强度。同一会话依次执行，可边运行边发送。断开浏览器后后端继续执行，重连可获取最新工作台状态。中断取消当前运行并暂停队列，继续会处理剩余指令。批准或拒绝待审批工具则继续原工具调用流程。

## 工作台截图与操作

![实际工作台页面，左侧为会话，中央为欢迎区，底部为带工具栏的输入框](docs/screenshots/workbench.png)

1. 从左侧新建或切换会话。每行的「⋯」菜单可重命名或从浏览器列表移除。移除前会确认，服务端会话与运行任务仍会保留。
2. 点击输入框上方的快捷指令可填入草稿。输入框内可添加文本附件、选择 Skill、模型和推理强度。附件支持 TXT、Markdown、CSV、JSON、YAML 和日志，最多 4 个，总文本不超过 64,000 字符。
3. 点击发送后可继续编辑和发送下一条，已接收的指令会显示排队状态。模型提供思考事件时，思考内容在正文上方流式展示。推理强度取决于模型支持。
4. 使用输入框右侧的中断或继续控制队列。工具要求确认时，工作台会展示调用参数和批准、拒绝按钮。

## 本地启动

默认界面由 [frontend/](frontend/) 下的独立 React 项目提供。单机开发无需安装或启动 Nacos。在项目根目录打开两个终端，分别启动后端和前端。

```bash
# 终端一
export AGENT_API_KEY='你的模型 API Key'
export AGENT_BASE_URL='https://api.openai.com/v1'
export AGENT_MODEL='gpt-4.1-mini'
python3 scripts/account.py create demo
./mvnw spring-boot:run

# 终端二
npm --prefix frontend ci
npm --prefix frontend run dev
```

账户管理命令在仓库根目录运行，使用与服务相同的 `AGENT_DATA_DIR`。每个账户只需创建一次。管理员执行 `python3 scripts/account.py rotate demo` 可重新签发令牌，执行 `python3 scripts/account.py disable demo` 可停用账户。数据库仅保存随机令牌的 SHA-256 摘要。下文 curl 示例中的 `AGENT_ACCESS_TOKEN` 为客户端变量，请填入签发的个人令牌。升级已有部署时，为原会话目录的实际所有者创建同名账户，原共享令牌失效。

打开 [http://localhost:5173](http://localhost:5173)，使用创建账户时输出的个人令牌登录。健康检查位于 [http://127.0.0.1:8080/actuator/health](http://127.0.0.1:8080/actuator/health)。没有模型 API Key 也能打开页面、连接 SSE 和查看配置，执行模型任务需要有效凭据。

访问后端 8080 端口的 `/` 或 `/index.html` 会跳转到独立前端，仍需单独启动 Vite。Vite 将 `/api` 请求代理到 Spring Boot。若 5173 端口已被占用，Vite 会报错退出。

`mvnw` 使用本机 Maven 和项目 settings。请先通过 `java -version` 和 `mvn -v` 确认 JDK 25 和 Maven。项目不会自动加载 `.env`，变量需由 Shell 或部署环境提供。

## 配置入口

主配置见 [application.yml](src/main/resources/application.yml)，环境变量模板见 [.env.example](.env.example)。

| 配置 | 说明 |
| --- | --- |
| `AGENT_API_KEY`、`AGENT_BASE_URL` | OpenAI 兼容模型凭据和 API 地址 |
| `AGENT_MODEL`、`AGENT_SELECTABLE_MODELS` | 默认模型及额外可选模型，额外列表用逗号分隔 |
| `AGENT_SKILLS_DIR` | 外部 Skill 目录，默认 `config/skills` |
| `AGENT_EXECUTION_MODE` | `local` 或 `sandbox`，默认本地 |
| `AGENT_SHELL_ENABLED` | 是否向 Agent 暴露 Shell 工具，默认关闭 |
| `AGENT_FRONTEND_URL` | 后端首页跳转的前端地址，默认 `http://localhost:5173/` |
| `AGENT_BACKEND_URL` | Vite 代理目标，默认 `http://127.0.0.1:8080` |
| `AGENT_NACOS_ENABLED` | 是否向 Nacos 发布工作台地址，默认 `false` |

### 单机开发与 Nacos 注册开关

按上面的本地启动步骤运行即可独立开发。如果当前终端已经开启注册，可用以下命令仅为本次启动关闭注册。

```bash
AGENT_NACOS_ENABLED=false ./mvnw spring-boot:run
```

在 IntelliJ IDEA 中，可将运行配置的 **Active profiles** 留空，并在环境变量中设置 `AGENT_NACOS_ENABLED=false`。

开关位于 [application-nacos.yml](src/main/resources/application-nacos.yml) 的 `agent.nacos.enabled`。仅加载 `nacos` profile 仍会保持注册关闭。需要注册时，按 [Nacos 接入指南](docs/nacos-integration.md) 配置服务地址、账号和 Agent 信息，设置 `AGENT_NACOS_ENABLED=true`，再执行 `./mvnw spring-boot:run -Dspring-boot.run.profiles=nacos`。后端启动就绪后发布一次持久化的 SSE 地址，不维护运行实例心跳。

## 构建与部署

```bash
./mvnw -B -ntp verify
npm --prefix frontend ci
npm --prefix frontend run build
java -jar target/agent-sdk-web-0.0.1-SNAPSHOT.jar
```

将 `frontend/dist` 单独部署为静态站点，启动 JAR 前将 `AGENT_FRONTEND_URL` 设为浏览器可访问的前端地址。将同源 `/api` 请求转发到后端，反向代理应关闭 SSE 响应缓冲，允许长连接。验证覆盖本地 Harness、工具调用、会话恢复、MCP、沙箱协议桩及工作台连续排队。

## 目录

| 路径 | 内容 |
| --- | --- |
| `frontend/` | 独立工作台、Vite 配置及依赖锁文件 |
| `src/main/java/com/example/agentweb/` | API、会话队列、Harness 与执行适配器 |
| `src/main/resources/` | 应用配置、内置 Skill 和工作区模板 |
| `src/test/` | 模型与 MCP 测试桩、Harness 和沙箱集成验证 |
| `config/` | MCP 示例和沙箱 Profile |
| `docs/` | 架构、扩展说明与实拍截图 |

## 工作台 SSE 接口

`POST /api/workbench/{user}/{session}`，请求携带 Bearer Token，响应为 `text/event-stream`。客户端订阅 `state` 事件并渲染 JSON 状态，命令请求读取首条状态后可关闭，独立的 `watch` 连接继续接收状态。

| action | 用途 |
| --- | --- |
| `watch` | 订阅会话状态，包括模型、Skill、队列和审批 |
| `send` | 提交 `message`、`model`，可带 `skills`、`effort`、`attachments` |
| `interrupt` | 取消当前执行并暂停会话队列 |
| `resume` | 继续处理剩余指令 |
| `approve` | 提交 `approval.replyId` 和按工具调用 ID 映射的 `decisions` |

```bash
curl -N http://127.0.0.1:8080/api/workbench/demo/example \
  -H "Authorization: Bearer $AGENT_ACCESS_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"action":"send","message":"用工具计算 128 × 36","model":"gpt-4.1-mini","skills":[]}'
```

工作台默认使用 SQLite，数据库位于 `AGENT_DATA_DIR/workbench.sqlite`。每会话最多排队 32 条指令，保留最近 50 条执行记录。重启后按原顺序处理待执行指令，暂停状态和待审批任务可恢复；异常退出时正在执行的指令标记为中断，以免重复调用工具。工作台 SSE 按会话保留最近 64 个状态快照，重连可传 `Last-Event-ID`，游标超出窗口时返回最新完整状态。Harness 会话、审批文件和工作区继续使用现有目录。

SQLite 适配器使用 MyBatis-Plus 读写数据库。数据库扩展点为 `WorkbenchStore`。接入 PostgreSQL、MySQL 或 Oracle 时，提供该接口的 Spring Bean、对应驱动和建表 SQL，并将 `agent.workbench.store` 设为新实现的名称。适配器必须原子提交检查点与同版本事件。SQLite 的[建表 SQL](src/main/resources/db/sqlite/schema.sql)随项目发布。以下是供直接调用 Harness 的接口。

## 直接调用 Harness 的 SSE API

```bash
curl -N http://127.0.0.1:8080/api/users/demo/sessions/session-1/chat \
  -H "Authorization: Bearer $AGENT_ACCESS_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"message":"计算128乘36，并查询上海当前时间","plan":false}'
```

| 方法 | 路径（前缀 `/api/users/{userId}/sessions/{sessionId}`） | 用途 |
| --- | --- | --- |
| POST | `/chat` | 启动 Agent 并流式返回事件 |
| GET | 空路径 | 查询运行状态、恢复待审批请求 |
| POST | `/approvals` | 提交工具审批并继续执行，返回 SSE |
| DELETE | `/run` | 取消当前执行 |

事件名使用 SDK 原始 `AgentEventType`，例如 `TEXT_BLOCK_DELTA`、`TOOL_CALL_START`、`TOOL_RESULT_END`、`REQUIRE_USER_CONFIRM`。数据为 Jackson 2 序列化的 SDK 事件 JSON，避免 Spring Boot 4 默认 Jackson 3 与 SDK Jackson 2 注解兼容问题。应用额外发送 `DONE` / `ERROR`；SSE id 只在一次请求内递增，不支持 Last-Event-ID 重放。错误发生在流开始后，通过 ERROR 事件通知；开始前的无凭据/会话冲突等返回 HTTP 错误。

客户端断开会取消本次执行。需要继续运行的后台任务应另接持久化任务队列；本项目是请求生命周期的流式执行服务。当前超时为连续 5 分钟没有事件，同一进程同一用户/会话只允许一个执行，冲突返回 409；不同会话并行。

## Harness 能力

入口为真实 `HarnessAgent`，并非仅包装 ReActAgent。启用或保留 SDK 的工作区上下文、显式会话 JSON 状态持久化、transcript、长期记忆工具及 hooks、默认上下文压缩及工具结果淘汰、规划模式、任务清单、动态 Skill 和子 Agent 管理。内置 `calculate` 和 `current_time` 通过 `@Tool` 注册并可自动执行。其他工具按 SDK 权限检查进入审批或执行，不使用 BYPASS。

每次请求创建并最终关闭 HarnessAgent，释放 MCP 客户端等资源；用户与会话 ID 必须匹配 `[a-zA-Z0-9_-]{1,64}`。工作区按用户/会话分目录放在 `.agent-data/`，保持稳定 agentId，重启后可恢复上下文。模板 `AGENTS.md`、`subagents/researcher.md` 首次使用时复制到会话工作区，已有文件不会覆盖。

执行后端由 `agent.execution.mode` 选择：`local`（默认）使用 LocalFilesystemSpec；`sandbox` 通过独立厂商适配器接入 SandboxFilesystemSpec，本期支持腾讯 CubeSandbox。Shell 工具仍由 `AGENT_SHELL_ENABLED` 单独控制，默认关闭。

主配置一直是 Spring Boot 的 `src/main/resources/application.yml`。现在 MCP 也可直接配置在 `agent.tools.mcp-servers` 下；旧的外部 `tools.json` 保留兼容，不再作为默认配置来源。完整架构、配置、生命周期及后续 OpenSandbox 扩展方法见 [沙箱集成方案](docs/sandbox-integration.md)。

选择沙箱模式：

```bash
export AGENT_EXECUTION_MODE=sandbox
export AGENT_SHELL_ENABLED=true
export SANDBOX_ENDPOINT='http://your-cube-api:3000'
export SANDBOX_API_KEY='你的管理 API Key'
export SANDBOX_ENVIRONMENT='已创建的模板 ID'
export CUBE_DATA_PLANE_URL='http://your-cube-proxy/sandbox/{sandboxId}/{port}'
./mvnw spring-boot:run
```

CubeSandbox 服务和模板需先部署；应用不会自动安装沙箱基础设施。Java Web 服务和模型调用仍在应用进程运行，沙箱承载文件、命令与 Skill 脚本执行。每轮创建独立运行实例，结束时保存工作区 tar 快照并删除实例，下一轮恢复文件；本期不保留虚拟机内存状态。模式切换需重启应用。

本地模式不要求任何沙箱服务或凭据。沙箱模式的配置、连接、快照或清理失败不会回退到宿主机执行。

## 工具审批

收到 REQUIRE_USER_CONFIRM 后，前端显示待审批工具。也可 GET 会话状态读取 `pending`，重启后仍可读取审批请求。提交所有待审批工具的 ID 和决策：

```json
{"replyId":"从事件取得","decisions":{"tool-call-id":true}}
```

POST 到 `/approvals`，true 批准、false 拒绝。工具参数来自服务端保存的请求，不接受客户端替换。replyId 过期返回 409；工具 ID 不全或多余返回 400。普通 chat 不会绕过待审批调用。

## MCP

推荐在 `application.yml` 中使用 Spring Boot 配置：

```yaml
agent:
  tools:
    allow: []
    deny: []
    mcp-servers:
      remote:
        transport: http
        url: http://127.0.0.1:3001/mcp
        timeout: 30s
```

也可通过 `AGENT_TOOLS_CONFIG=config/tools.example.yml` 指定外部 SDK 格式 YAML，或继续指向原 `config/tools.json`。外部文件整体覆盖 `agent.tools`，不会合并；显式配置的文件不存在会报错。外部 SDK 文件的根键为 `mcpServers`，Spring Boot 主配置键为 `agent.tools.mcp-servers`。主 YML 变更需重启；外部文件在新执行时重新读取。

本地模式支持 `stdio`、`sse`、`http`（Streamable HTTP）。沙箱模式本期支持远程 HTTP/SSE MCP，并拒绝 stdio，防止在应用主机意外启动工具进程。未来可单独实现沙箱内 stdio 通道或对接沙箱 MCP Gateway。配置的服务连接失败会使本次执行报错；`enable-tools`（外部 SDK 文件为 `enableTools`）可限制导入工具。真实凭据用环境变量或受保护的外部配置提供。

## Skill 与子 Agent

内置 `src/main/resources/skills/report-assistant/SKILL.md`，通过 ClasspathSkillRepository 加载，打包后仍可用。外部目录默认为 `config/skills`，支持以下结构：

```text
config/skills/<skill-name>/SKILL.md
```

Skill 必须包含 YAML front matter 的 name、description。请求中提示“使用报告助手生成报告”可触发按需 load_skill_through_path。FileSystemSkillRepository 在新请求重建，新增 Skill 无需重启。会话工作区自身的 skills 由 Harness 默认仓库管理。子 Agent 示例位于 `src/main/resources/agent-workspace/subagents/researcher.md`，遵循 SDK 的声明式加载规则。

## 配置与运行边界

Spring Security 在进入工作台或 Harness 接口前校验账户和路径所有者。会话状态、审批和工作区继续按用户及会话分目录。HTTP 授权仅约束服务接口；本地 Shell 和自定义工具使用服务进程的操作系统权限。多用户环境应使用隔离的执行后端处理不受信任的工具代码。

健康检查：`GET /actuator/health`。打包后运行：`java -jar target/agent-sdk-web-0.0.1-SNAPSHOT.jar`。

测试使用本地 OpenAI SSE stub 驱动真实 Harness/工具调用，不需要付费模型 Key。验证工具闭环、跨实例历史恢复、会话隔离、SSE 顺序、并发冲突、取消执行与资源释放；真实云模型与用户自有 MCP 服务需配置后验证。沙箱测试使用 CubeSandbox v0.9.1 协议兼容的本地控制面/envd 桩，覆盖真实 Java HTTP 适配器和 Harness 闭环；尚未连接用户实际的 KVM/CubeSandbox 集群。

## 项目路线图

[独立路线图](ROADMAP.zh-CN.md)

### 已实现

| 模块 | 当前能力 |
| --- | --- |
| 工作台 | 多会话切换、重命名、列表移除、快捷指令、文本附件、模型与 Skill 选择 |
| 执行 | 会话内串行队列、断线后继续运行、SSE 状态同步、中断、恢复队列和工具审批 |
| Harness | 会话状态、工作区、记忆、上下文压缩、规划与子 Agent |
| 工具 | Java 工具、MCP、内置及外部 Skill。沙箱模式支持远程 HTTP/SSE MCP |
| 沙箱 | 本地与 CubeSandbox 模式、独立适配器、文件快照和运行资源清理 |
| 验证 | Maven 集成测试、模型与 MCP 测试桩、CubeSandbox 协议桩和前端生产构建 |

### 待补全

| 优先级 | 工作项 | 完成标准 |
| --- | --- | --- |
| P0 | CubeSandbox 真实环境联调 | 用目标集群验证命令、文件、超时、快照恢复和资源清理 |
| P1 | 完善执行恢复与多实例支持 | 对中断任务定义可恢复检查点，验证队列并发控制和故障行为 |
| P1 | 模型供应商配置 | 按模型配置端点、凭据和能力，前端根据能力展示推理选项 |
| P1 | 附件与制品 | 支持独立文件存储、下载和工作区投递，并校验大小和访问权限 |
| P1 | 浏览器回归测试 | 覆盖发送、重连、模型切换、会话菜单、审批与移动端 |
| P2 | OpenSandbox 适配器 | 复用通用接口，通过生命周期、命令、文件和清理契约测试 |
| P2 | 运维与观测 | 记录任务耗时、工具失败、SSE 重连和沙箱回收情况 |

## Star 增长曲线

[![GitHub Star 累计增长曲线](https://api.star-history.com/svg?repos=zhangrw/agent-java&type=Date)](https://www.star-history.com/#zhangrw/agent-java&Date)
