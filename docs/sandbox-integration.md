# 可选沙箱执行与适配器集成方案

## 当前配置格式与调整

Spring Boot 主配置原本就是 `src/main/resources/application.yml`，无需将它从其他格式转换。原 `config/tools.json` 是 AgentScope MCP/工具扩展配置，与主配置不是同一层。此次改造将运行模式、通用沙箱参数、厂商参数及 MCP 主配置统一接入 Spring Boot YML，保留外部 JSON/YAML 兼容入口。

- `application.yml`：Spring Boot、模型、工具、执行模式和沙箱配置。
- `config/application-sandbox.yml`：在仓库目录使用 sandbox profile 的示例。
- `config/tools.example.yml`：可选的外部 SDK 格式工具配置；显式 `AGENT_TOOLS_CONFIG` 指向后才生效。
- `config/tools.json` / `tools.example.json`：兼容旧配置，不再默认加载。
- `SKILL.md`、`AGENTS.md`：Agent 内容资源，保留 Markdown。
- `pom.xml`：Maven 构建文件，保留 XML。
