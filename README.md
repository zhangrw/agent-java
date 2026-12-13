# AgentScope Harness Web

English · [简体中文](README.zh-CN.md)

A web workbench for running and supervising agents. The React frontend manages conversations and renders live execution updates. The Spring Boot backend runs AgentScope Harness, queues instructions, calls models and tools, and manages workspaces.

[Roadmap](#project-roadmap) · [Sandbox integration guide (Chinese)](docs/sandbox-integration.md)

## Technology stack

| Layer | Stack | Responsibility |
| --- | --- | --- |
| Frontend | React 19, Ant Design 6, Ant Design X 2, Vite 7 | Conversations, composer, streaming output, tool approval |
| API | Spring Boot 4.2.1, WebFlux, Reactor, SSE | Access checks, session queues, state updates |
| Agent | Java 25, AgentScope Java 2.0.5 | Model calls, tools, Skills, memory, planning, subagents |
| Execution | Local filesystem or Tencent CubeSandbox | Workspace files and commands |
| Build | Maven 3.9+, Node.js 22.12+ or 24, npm | Spring Boot JAR and static frontend assets |

```mermaid
flowchart LR
    UI["React workbench"] -->|"POST /api/workbench · SSE"| API["Spring WebFlux"]
    API --> Q["Per-session queue"]
    Q --> H["AgentScope Harness"]
    H --> M["OpenAI-compatible model"]
    H --> T["Java tools / MCP / Skills"]
    H --> W["Local workspace or CubeSandbox"]
    API -->|"Live session state"| UI
```

Each instruction carries its model, Skill selection, and reasoning effort. The backend runs instructions in order for each session. Disconnecting the browser leaves the queue running. Reconnecting returns its latest state.

## Workbench

![Running Agent workbench with session navigation, prompt shortcuts, and the composer](docs/screenshots/workbench.png)

1. Create or switch conversations in the left sidebar. Use the **⋯** menu to rename a conversation or remove it from this browser's list. Removal requires confirmation and preserves server records and running tasks.
2. Pick a prompt shortcut or write your own instruction. The composer contains attachment, Skill, reasoning effort, model, and send controls.
3. Send additional instructions while the agent is busy. Watch queued instructions, tool calls, streamed replies, and provider-supplied thinking content. Reasoning effort and thinking output depend on the selected model.
4. Interrupt the current run to pause the queue. Resume to process remaining instructions. When a tool needs approval, inspect its arguments and approve or deny it to continue the suspended call.

Text attachments support TXT, Markdown, CSV, JSON, YAML, and log files. A message can include up to four files and 64,000 attachment characters in total.

## Quick start

Run the backend and frontend in separate terminals from the repository root.

```bash
# Terminal 1
export AGENT_API_KEY='your model API key'
export AGENT_BASE_URL='https://api.openai.com/v1'
export AGENT_MODEL='gpt-4.1-mini'
export AGENT_ACCESS_TOKEN='your local API access token'
./mvnw spring-boot:run

# Terminal 2
npm --prefix frontend ci
npm --prefix frontend run dev
```

Open [localhost:5173](http://localhost:5173), click **连接后端** (Connect backend), and enter the access token. The UI and SSE connection can be previewed without a model key. Running an agent requires valid model credentials. Backend health is available at [localhost:8080/actuator/health](http://localhost:8080/actuator/health).

The repository's `mvnw` script uses a locally installed Maven. The application reads environment variables from the process environment. See [.env.example](.env.example) for examples.
