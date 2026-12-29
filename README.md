# AgentScope Harness Web

English · [简体中文](README.zh-CN.md)

A Java and React workbench for running and supervising AI agents with AgentScope Harness. Queue instructions per conversation, stream replies and tool activity over SSE, and approve tool calls from the browser. The Spring Boot backend supports configurable models, Skills, MCP tools, and local or CubeSandbox execution.

[![GitHub stars](https://img.shields.io/github/stars/zhangrw/agent-java?style=flat&label=Stars)](https://github.com/zhangrw/agent-java/stargazers)

[Roadmap](#project-roadmap) · [Sandbox integration guide (Chinese)](docs/sandbox-integration.md) · [Optional Nacos Agent Registry (Chinese)](docs/nacos-integration.md)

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

The default UI is the standalone React app in [frontend/](frontend/). Local development requires no Nacos server. Run the backend and frontend in separate terminals from the repository root.

```bash
# Terminal 1
export AGENT_API_KEY='your model API key'
export AGENT_BASE_URL='https://api.openai.com/v1'
export AGENT_MODEL='gpt-4.1-mini'
python3 scripts/account.py create demo
./mvnw spring-boot:run

# Terminal 2
npm --prefix frontend ci
npm --prefix frontend run dev
```

Open [localhost:5173](http://localhost:5173), sign in with the personal token printed when creating the account. The UI and SSE connection can be previewed without a model key. Running an agent requires valid model credentials. Backend health is available at [localhost:8080/actuator/health](http://localhost:8080/actuator/health).

Run account commands once per account from the repository root using the same `AGENT_DATA_DIR` as the service. Use `python3 scripts/account.py rotate demo` to issue a replacement token or `python3 scripts/account.py disable demo` to disable access on subsequent requests. SQLite stores only a SHA-256 digest of each random token. In the curl examples, set the client variable `AGENT_ACCESS_TOKEN` to the issued token. On upgrade, provision each existing username for its actual owner to retain access to existing workspaces. The former shared token is retired.

Spring Boot redirects `/` and `/index.html` on port 8080 to the frontend. Start Vite separately even when opening the backend URL. Vite proxies `/api` to Spring Boot and exits if port 5173 is busy.

The repository's `mvnw` script uses a locally installed Maven. The application reads environment variables from the process environment. See [.env.example](.env.example) for examples.

## Configuration

Spring Boot loads [application.yml](src/main/resources/application.yml). Use environment variables for credentials and deployment-specific values.

| Setting | Purpose |
| --- | --- |
| `AGENT_API_KEY`, `AGENT_BASE_URL` | OpenAI-compatible provider credentials and endpoint |
| `AGENT_MODEL`, `AGENT_SELECTABLE_MODELS` | Default model and comma-separated alternatives on that endpoint |
| `AGENT_SKILLS_DIR` | External Skill directory, defaults to `config/skills` |
| `AGENT_EXECUTION_MODE` | `local` by default or `sandbox` |
| `AGENT_SHELL_ENABLED` | Expose the shell tool to the Agent. Defaults to false |
| `AGENT_FRONTEND_URL` | Browser URL for the backend redirect. Defaults to `http://localhost:5173/` |
| `AGENT_BACKEND_URL` | Vite proxy target. Defaults to `http://127.0.0.1:8080` |
| `AGENT_NACOS_ENABLED` | Publish the workbench endpoint to Nacos. Defaults to `false` |

### Running with or without Nacos

The quick start runs independently. If your shell already enables registration, disable it for one launch with `AGENT_NACOS_ENABLED=false ./mvnw spring-boot:run`. In IntelliJ IDEA, leave **Active profiles** empty and set `AGENT_NACOS_ENABLED=false` in the run configuration.

The switch is `agent.nacos.enabled` in [application-nacos.yml](src/main/resources/application-nacos.yml). Loading the `nacos` profile alone leaves registration off. To publish, follow the [Nacos setup guide (Chinese)](docs/nacos-integration.md), set `AGENT_NACOS_ENABLED=true`, and run `./mvnw spring-boot:run -Dspring-boot.run.profiles=nacos`. The backend publishes a persistent SSE endpoint once at startup. It does not send runtime instance heartbeats.

### Skills and execution

Store Skills as `config/skills/<name>/SKILL.md` with YAML front matter containing `name` and `description`. Configure MCP under `agent.tools.mcp-servers` or point `AGENT_TOOLS_CONFIG` to an external YAML or legacy JSON file. Local mode supports stdio, Streamable HTTP, and SSE. Sandbox mode supports remote HTTP and SSE.

To use CubeSandbox, deploy CubeAPI and CubeProxy and prepare a template. Set `AGENT_EXECUTION_MODE=sandbox`, `SANDBOX_ENDPOINT`, `SANDBOX_ENVIRONMENT`, and the deployment's API key and data-plane route as needed. See the [sandbox profile](config/application-sandbox.yml) and [integration guide](docs/sandbox-integration.md). The Agent remains in Spring Boot while the selected backend runs workspace and command operations.

## SSE API

Send a JSON action to `POST /api/workbench/{user}/{session}` with a Bearer token. The endpoint emits `state` events containing JSON. The frontend maintains a `watch` connection and sends commands as separate requests to the same endpoint.

| Action | Payload or effect |
| --- | --- |
| `watch` | Subscribe to the catalog, queue, replies, and approval state |
| `send` | Supply `message`, `model`, and optionally `skills`, `effort`, and `attachments` |
| `interrupt` | Cancel current execution and pause the queue |
| `resume` | Process the remaining queued instructions |
| `approve` | Supply `approval.replyId` and `approval.decisions`, keyed by tool call ID |

```bash
curl -N http://127.0.0.1:8080/api/workbench/demo/example \
  -H "Authorization: Bearer $AGENT_ACCESS_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"action":"send","message":"Calculate 128 × 36 using a tool","model":"gpt-4.1-mini"}'
```

Direct Harness clients can use the existing `/api/users/{userId}/sessions/{sessionId}` routes for chat, status, approval, and cancellation. See the [direct API examples](README.zh-CN.md#直接调用-harness-的-sse-api).

## Build and deployment

```bash
./mvnw -B -ntp verify
npm --prefix frontend ci
npm --prefix frontend run build
java -jar target/agent-sdk-web-0.0.1-SNAPSHOT.jar
```

Serve `frontend/dist` separately, set `AGENT_FRONTEND_URL` to its public URL before starting the JAR, and proxy same-origin `/api` requests to the backend. Disable SSE buffering at the proxy and allow long-lived connections. Automated checks cover Harness execution, MCP, workbench queueing, and a protocol-compatible CubeSandbox fixture.

## Repository layout and current boundaries

| Path | Contents |
| --- | --- |
| `frontend/` | React workbench and Vite configuration |
| `src/main/java/com/example/agentweb/` | APIs, queue, Harness, execution adapters |
| `src/main/resources/` | App configuration, bundled Skills, workspace templates |
| `src/test/` | Harness, MCP, queue, and sandbox integration tests |
| `config/` | MCP examples and sandbox profile |
| `docs/` | Integration guide and screenshots |

The single-instance workbench stores up to 32 queued instructions and 50 history entries per session in `AGENT_DATA_DIR/workbench.sqlite`. On restart it drains queued instructions in order, preserves pauses and approvals, and marks interrupted executions to avoid retrying tool calls. Workbench SSE accepts a session-scoped `Last-Event-ID` to replay the most recent 64 state snapshots, falling back to the current snapshot for expired cursors. Harness sessions, approval files, and workspaces use their existing directories.

The SQLite adapter uses MyBatis-Plus mappers. To add PostgreSQL, MySQL, or Oracle, supply a `WorkbenchStore` bean, driver and schema, then select the adapter via `agent.workbench.store`. Commit each checkpoint and its event in one transaction. The [SQLite schema](src/main/resources/db/sqlite/schema.sql) is included.

## Project roadmap

[Standalone roadmap](ROADMAP.md)

### Implemented

| Area | Current capabilities |
| --- | --- |
| Workbench | Conversation switching and renaming, removal from the browser list, prompt shortcuts, text attachments, model and Skill selection |
| Execution | Per-session queue, SSE state updates, execution after browser disconnect, interruption, queue resume, and tool approvals |
| Harness | Conversation state, workspace, memory, context compaction, planning, and subagents |
| Tools | Java tools, MCP, and bundled or external Skills |
| Sandbox | Local and CubeSandbox backends, separate provider adapters, workspace snapshots, and runtime cleanup |
| Verification | Maven integration tests, model and MCP fixtures, a CubeSandbox protocol fixture, and a frontend production build |

### Planned

| Priority | Work | Acceptance criteria |
| --- | --- | --- |
| P0 | Live CubeSandbox validation | Verify commands, files, deadlines, snapshots, and cleanup against a real cluster. |
| P1 | Recoverable runs and multi-instance execution | Define checkpoints for resumable tasks and verify scheduling and failure recovery across instances. |
| P1 | Model provider configuration | Configure endpoints, credentials, and capabilities per model. Show reasoning controls where supported. |
| P1 | Attachments and artifacts | Add independent storage, downloads, and workspace delivery with size and authorization checks. |
| P1 | Browser regression tests | Cover sending, reconnecting, model switching, session menus, approvals, and mobile layouts. |
| P2 | OpenSandbox adapter | Implement the shared provider interface and pass lifecycle, command, file, and cleanup contract tests. |
| P2 | Observability | Record task duration, tool failures, SSE reconnects, and sandbox cleanup outcomes. |

## Star history

[![Cumulative GitHub stars over time](https://api.star-history.com/svg?repos=zhangrw/agent-java&type=Date)](https://www.star-history.com/#zhangrw/agent-java&Date)
