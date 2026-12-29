# 本地 Nacos Agent Registry

工作台已有 HTTP/SSE 调用协议。启用后，应用会将一个明确配置的工作台会话地址发布到 Nacos 3.3 Agent Registry，使用 `agent-web-sse` 协议。消费者发现地址后，按工作台接口发送 HTTP POST 并读取 SSE。

## 启动本地 Nacos

Compose 使用 Nacos 3.3.0 单机模式和内置 Derby，无需部署 MySQL 等外部数据库。数据保存在本地 Docker 卷。Nacos 控制台使用 18080，工作台仍可使用 8080。

```bash
export NACOS_AUTH_TOKEN="$(openssl rand -base64 48)"
export NACOS_AUTH_IDENTITY_KEY=agent_local
export NACOS_AUTH_IDENTITY_VALUE="$(openssl rand -hex 24)"
docker compose -f config/nacos-compose.yml up -d
```

打开 <http://127.0.0.1:18080> 初始化账号密码。保留生成的鉴权配置供后续重建容器。用于发布的账户需要目标命名空间的 Agent 发布权限。

## 启用应用接入

在继续使用工作台既有模型和 API 鉴权配置的基础上，设置以下变量，并加载项目提供的 `nacos` profile。

```bash
export AGENT_NACOS_ENABLED=true
export AGENT_NACOS_SERVER_URL=http://127.0.0.1:8848/nacos
export AGENT_NACOS_USERNAME=nacos
read -rs -p 'Nacos 密码: ' AGENT_NACOS_PASSWORD
export AGENT_NACOS_PASSWORD
export AGENT_NACOS_NAMESPACE=public
export AGENT_NACOS_AGENT_NAME=agent-workbench
export AGENT_NACOS_VERSION=1.0.0
export AGENT_NACOS_ENDPOINT=http://127.0.0.1:8080/api/workbench/demo/nacos
./mvnw spring-boot:run -Dspring-boot.run.profiles=nacos
```

默认启动和仅加载 profile 都不会连接 Nacos。显式开启后缺少必填项会在启动时报告配置错误。配置齐全时，应用就绪后发布一次；网络或发布失败会记录日志，工作台仍可使用。

在 Nacos 控制台的 AI Registry → Agent Registry 中确认版本状态为 online，再用 RAD 按名称发现接口。消费者需要单独提供接口路径所属账户的个人 Bearer Token。部署到不同主机时，应填写消费者可达的地址。仓库示例使用一个固定会话，同一地址的调用共享队列和会话历史。

发布的是持久化声明地址，应用停止后记录仍存在。需要修改已发布定义时，配置新版本。需审批的命名空间在审批发布完成后才可发现该版本。本接入不维护运行实例心跳。

- [Nacos 单机部署文档](https://www.nacos.io/en/docs/latest/manual/admin/deployment/deployment-standalone/)
- [Nacos Agent 发布和发现接口](https://nacos.io/en/docs/latest/manual/user/open-api/)
