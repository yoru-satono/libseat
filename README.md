# LibSeat ASP.NET Core

LibSeat 的 .NET 10 后端。阶段 01 提供 `GET /api/v1/libraries/{id}`，其中 `id` 使用标准的带连字符 UUID 格式。用同一套 HTTP 契约用例对照 Java `86ea67f` 和 ASP.NET Core 两套实现。

## 启动测试数据库

准备 .NET 10 SDK、JDK 25、Maven、Docker Compose、OpenSSL、uv 和 Python 3.14。以下命令在 `libseat-cs` 根目录执行。数据库仅绑定本机，Java 使用 `15441`，.NET 使用 `15442`。两库各自从 `backend/sql/init` 初始化，停止容器会清空测试数据。

```sh
export LIBSEAT_CONTRACT_DB_PASSWORD="$(openssl rand -hex 24)"
docker compose -f compose.contract.yml up -d --wait
```

后续终端使用同一个 `LIBSEAT_CONTRACT_DB_PASSWORD` 值。

## 启动两个后端

在一个终端构建并运行 Java 基线。相邻 `../libseat` 工作区应对应提交 `86ea67f`。

```sh
cd ../libseat/backend
mvn -B -DskipTests package
SPRING_DOCKER_COMPOSE_ENABLED=false APP_SCHEDULING_ENABLED=false \
  ANALYTICS_ENABLED=false AI_ENABLED=false AI_KNOWLEDGE_ENABLED=false \
  DB_HOST=127.0.0.1 DB_PORT=15441 DB_NAME=libseat DB_USER=libseat \
  DB_PASSWORD="$LIBSEAT_CONTRACT_DB_PASSWORD" JWT_SECRET="$(openssl rand -base64 32)" \
  SERVER_PORT=18081 SERVER_ADDRESS=127.0.0.1 \
  java -jar target/backend-0.0.1-SNAPSHOT.jar
```

在另一个终端从 `libseat-cs` 根目录构建并运行 .NET 后端。

```sh
dotnet build backend/LibSeat.Api.csproj
ConnectionStrings__LibSeat="Host=127.0.0.1;Port=15442;Database=libseat;Username=libseat;Password=$LIBSEAT_CONTRACT_DB_PASSWORD" \
  dotnet run --project backend/LibSeat.Api.csproj --no-build -- --urls http://127.0.0.1:18082
```

## 运行契约测试

两个后端都已监听各自的端口后，从 `libseat-cs` 根目录执行以下命令。每条用例分别请求 Java 和 .NET，覆盖种子图书馆、查无记录和 UUID 格式错误。

```sh
LIBSEAT_JAVA_BASE_URL=http://127.0.0.1:18081/api/v1 \
  LIBSEAT_DOTNET_BASE_URL=http://127.0.0.1:18082/api/v1 \
  uv run --locked --project test pytest test/tests
```

验收后按 `Ctrl+C` 停止两个后端，再运行 `docker compose -f compose.contract.yml down` 清理本次测试数据库。
