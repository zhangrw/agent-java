# AgentScope Harness Web

[English](README.md) · 简体中文
一个前后端分离的 Agent 工作台。浏览器负责会话、指令和执行状态展示，Spring Boot 后端负责模型调用、任务排队、工具审批、Skill 加载与本地或沙箱执行。

**当前可用** · 连续发送指令、SSE 实时反馈、按指令选择模型和 Skill、文本附件、工具审批、会话中断与队列继续、CubeSandbox 可选执行后端。

[路线图](ROADMAP.zh-CN.md) · [沙箱集成与适配器扩展](docs/sandbox-integration.md)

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

在项目根目录打开两个终端。

```bash
# 终端一
export AGENT_API_KEY='你的模型 API Key'
export AGENT_BASE_URL='https://api.openai.com/v1'
export AGENT_MODEL='gpt-4.1-mini'
export AGENT_ACCESS_TOKEN='你的本地接口访问令牌'
./mvnw spring-boot:run

# 终端二
npm --prefix frontend ci
npm --prefix frontend run dev
```

打开 [http://localhost:5173](http://localhost:5173)，点击「连接后端」，填入与后端一致的访问令牌。健康检查位于 [http://127.0.0.1:8080/actuator/health](http://127.0.0.1:8080/actuator/health)。没有模型 API Key 也能打开页面、连接 SSE 和查看配置，执行模型任务需要有效凭据。

`mvnw` 使用本机 Maven 和项目 settings。请先通过 `java -version` 和 `mvn -v` 确认 JDK 25 和 Maven。项目不会自动加载 `.env`，变量需由 Shell 或部署环境提供。
