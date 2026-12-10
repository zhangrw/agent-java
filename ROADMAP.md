# Roadmap

English · [简体中文](ROADMAP.zh-CN.md)

The single-instance workbench is implemented. The next priorities are durable execution, user-level authorization, and validation against a live sandbox deployment.

## Implemented

| Area | Current capabilities |
| --- | --- |
| Workbench | Conversation switching and renaming, removal from the browser list, prompt shortcuts, text attachments, model and Skill selection |
| Execution | Per-session queue, SSE state updates, execution after browser disconnect, interruption, queue resume, and tool approvals |
| Harness | Conversation state, workspace, memory, context compaction, planning, and subagents |
| Tools | Java tools, MCP, and bundled or external Skills |
| Sandbox | Local and CubeSandbox backends, separate provider adapters, workspace snapshots, and runtime cleanup |
| Verification | Maven integration tests, model and MCP fixtures, a CubeSandbox protocol fixture, and a frontend production build |

## Planned

| Priority | Work | Acceptance criteria |
| --- | --- | --- |
| P0 | Durable queues and run history | Recover queued tasks and approvals after restart. Allow clients to resume the event stream from a cursor. |
| P0 | User and session authorization | Scope session reads, writes, approvals, and file access to an authenticated user. |
| P0 | Live CubeSandbox validation | Verify commands, files, deadlines, snapshots, and cleanup against a real cluster. |
| P1 | Recoverable runs and multi-instance execution | Define checkpoints for resumable tasks and verify scheduling and failure recovery across instances. |
| P1 | Model provider configuration | Configure endpoints, credentials, and capabilities per model. Show reasoning controls where supported. |
| P1 | Attachments and artifacts | Add independent storage, downloads, and workspace delivery with size and authorization checks. |
| P1 | Browser regression tests | Cover sending, reconnecting, model switching, session menus, approvals, and mobile layouts. |
| P2 | OpenSandbox adapter | Implement the shared provider interface and pass lifecycle, command, file, and cleanup contract tests. |
| P2 | Observability | Record task duration, tool failures, SSE reconnects, and sandbox cleanup outcomes. |

See the [README](README.md) for setup and deployment.
