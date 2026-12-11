# 校园图书借阅行为分析与推荐系统（项目 17）

基于 **Java + Spring Boot 3 + MyBatis-Plus + Flyway + PostgreSQL（本地免安装 H2 兜底）** 构建的校园图书借阅分析与推荐系统后端。

## 1. 环境要求

- JDK 21+（本机已验证 OpenJDK 27 + `--release 21`）
- Apache Maven 3.9+
- 数据库：
  - **本地快速开发（默认 `h2`）**：零配置，自动在 `./data/campus_library` 创建本地文件库
  - **目标部署与并发验收（`postgres`）**：通过 `docker compose up -d postgres` 一键启动 PostgreSQL 16

## 2. 环境配置

```bash
# 复制环境变量模板（真实云密钥写入 .env，严禁提交到 Git）
cp .env.example .env
```

如需切换为 PostgreSQL：

```bash
docker compose up -d postgres
export SPRING_PROFILES_ACTIVE=postgres
```

## 3. 启动项目与装载初始化数据（DU-10 / 第 13.1 节样例）

启动时 Flyway 会自动执行建表脚本（`V1__init_schema.sql`）。可通过启动参数装载课程标准初始化数据：

```bash
# 启动并自动装载初始化数据（幂等，重复执行不会产生重复数据或库存漂移）
mvn spring-boot:run -Dspring-boot.run.arguments="--seed"

# 清空当前演示库并重置为第 13.1 节标准样例（用于 SIM-01 ~ SIM-11 独立对照验证）
mvn spring-boot:run -Dspring-boot.run.arguments="--seed-reset"
```

启动后访问健康检查接口验证运行状态：
- 健康检查：`http://127.0.0.1:8080/health`
- H2 数据库控制台（仅 `h2` 模式）：`http://127.0.0.1:8080/h2-console`

### 初始化数据集摘要（模拟当天 `2026-11-20`）

- **专业（2 个）**：软件工程（SE：A1、A2、A5）、信息管理（IM：A3、A4、A6）
- **账号（9 个）**：
  - 学生：`a1` ~ `a6`
  - 图书馆管理员：`librarian`
  - 采购员：`buyer`
  - 系统管理员：`sysadmin`
  - 默认演示密码由环境变量 `SEED_DEFAULT_PASSWORD` 控制（默认 `CampusLib#2026`，以 BCrypt 哈希存储）
- **馆藏书目（15 种，`book_id` 101–115）**：含 `115 人工智能概论`（可借 1 本，有效预约 3 人：A2/A3/A5）及 `104 算法设计`（在借 1 本，可借 0 本）
- **借阅记录（17 条，L01–L17）**：含 4 条在借记录（L02/L05/L09/L10）覆盖到期差值 `-1 / 0 / 3 / 4` 天边界
- **对象存储元数据（16 条）**：每本书 1 条私有封面对象，101 号书另含 1 条私有附件对象

## 4. 运行自动化测试

```bash
mvn test
```

### PostgreSQL 16 初始化验收（B-W1-1 / INIT-01）

每名组员在项目根目录启动 PostgreSQL。首次验收时创建专用数据库 `campus_library_init01`，后续复跑可复用。初始化测试会重置目标库的数据。

```bash
docker compose up -d --wait postgres
docker compose exec -T postgres postgres --version
docker compose exec -T postgres sh -ec 'createdb -U "$POSTGRES_USER" campus_library_init01'
```

如果修改了 Compose 的数据库端口、用户或密码，在执行 Maven 前将对应的 `DB_PORT`、`DB_USER`、`DB_PASSWORD` 导出到当前终端。

```bash
SEED_DEFAULT_PASSWORD='CampusLib#2026' \
SPRING_DATASOURCE_PASSWORD="${DB_PASSWORD:-campus_library_dev}" \
mvn '-Dtest=SeedDatasetServiceTest#init01_seedIsIdempotentAndMatchesChapter13' \
  -Dspring.datasource.url="jdbc:postgresql://127.0.0.1:${DB_PORT:-5432}/campus_library_init01" \
  -Dspring.datasource.username="${DB_USER:-campus_library}" \
  -Dspring.datasource.driver-class-name=org.postgresql.Driver \
  -Dspring.flyway.locations=classpath:db/migration/postgres \
  test
```

通过时，Flyway 日志显示 PostgreSQL 16，Maven 汇总显示 1 项测试通过。该用例验证重复装载不会产生重复数据或库存漂移，包含 15 种书、2 个专业，以及 115 号书可借 1 本、有效预约 3 人。每名组员记录提交号、数据库版本和测试结果。

## 5. 已实现 REST 接口（第 1—3 周）

| 方法 | 路径 | 允许角色 | 说明 |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/auth/csrf` | 公开 | 取得当前会话的 `csrf_token` |
| `POST` | `/api/auth/login` | 公开 | 四角色登录 |
| `GET` | `/api/auth/me` | 四种已登录角色 | 查看当前会话 |
| `POST` | `/api/auth/logout` | 持会话的客户端 | 退出并注销会话 |
| `GET` | `/api/books` | 学生、图书馆管理员 | 馆藏检索：`keyword`/`category`/`page`/`size`（默认 20、上限 50） |
| `POST` | `/api/books` | 图书馆管理员 | 新书登记，初始可借量等于馆藏总数、`version=1` |
| `GET` | `/api/analysis/ranking` | 图书馆管理员 | 借阅榜 Top 10（次数降序、`book_id` 升序） |
| `GET` | `/api/analysis/major-recommendation` | 学生 | 按本人专业推荐，排除本人在借 |
| `GET` | `/api/recommendations/similar` | 学生 | 相似借阅推荐，返回 `snapshot_id`、`expires_at` 与证据 |
| `GET` | `/api/recommendations/similar/{snapshotId}/export` | 学生 | 按同次快照导出 UTF-8 CSV（本人、10 分钟有效） |
| `POST` | `/api/circulation/checkout` | 学生、图书馆管理员 | 借出（幂等 `requestId`） |
| `POST` | `/api/circulation/checkin` | 学生、图书馆管理员 | 归还 |
| `POST` | `/api/circulation/reservations` | 学生 | 预约/取消 |
| `GET` | `/api/circulation/students` | 图书馆管理员 | 返回代办对象的编号、试验代号及 `borrow_allowed`。停用或转角色后仍有未归还记录的账号仅可归还 |
| `GET` | `/api/circulation/loans` | 学生、图书馆管理员 | 借阅记录 |
| `GET` | `/api/circulation/reservations` | 学生、图书馆管理员 | 预约记录 |
| `GET/POST/PUT` | `/api/admin/accounts`、`/api/admin/majors` | 系统管理员 | 账号与专业维护 |
| `GET/PUT` | `/api/admin/clock` | 图书馆管理员，须开启实验时钟 | 读取、设置或恢复业务日期 |
| `GET` | `/health` | 公开 | 依赖与初始化状态诊断 |

接口详设与角色 C 验收记录见 `docs/角色C-第1-2周完成说明.md` 与
`docs/角色C-第3周完成说明.md`。

### 请求与会话约定（A-W3-1）

客户端先调用 `GET /api/auth/csrf`，保存会话 Cookie，并在所有 API 写请求（含登录和退出）中发送 `X-CSRF-Token`。登录成功后会话 ID 和令牌同时更新，后续写请求使用登录响应中的新 `csrf_token`，或重新调用取令牌接口。浏览器页面会自动处理这些步骤。

接口失败返回 JSON，包含 `error_code`、`message` 与 `request_id`。客户端可发送 UUID 格式的 `X-Request-Id` 用于排查错误。借还、预约和登记仍用请求体中的 `requestId` 保证幂等，建议头部使用同一个 UUID。

会话 Cookie 使用 `HttpOnly` 和 `SameSite=Lax`。通过 HTTPS 部署时设置 `SESSION_COOKIE_SECURE=true`。

### 实验时钟（B-W1-2 / DU-07）

图书馆管理员登录后可通过 `GET /api/admin/clock` 查询当前业务日期 `today` 和 `clock_version`，通过 `PUT /api/admin/clock` 设置模拟日期。请求体传 `{"sim_date":"2026-11-21"}` 设置日期，传 `{"sim_date":null}` 恢复 `Asia/Shanghai` 的真实日期。每次写入成功后版本递增 1，响应返回生效的日期和版本。

设置 `ENABLE_EXPERIMENTAL_CLOCK=false` 并重启后，管理接口返回 `403`，借还使用真实日期。

图书馆管理员可从「代办借还」进入，选定学生后借出指定书目，或在借阅记录中归还。业务日期早于借出日时，系统拒绝归还并保留在借状态和库存。

### 流通后的采购建议刷新（A-W2-1）

借出、归还、预约和取消成功提交后，后台按书目 ID 和已提交版本调用 `PurchaseSuggestionRefresher`。角色 B 的 DU-06 服务注册为该接口的 Spring Bean 后即可接收刷新请求。云调用超时应抛出 `TimeoutException`，后台将 `timeout` 记录到 `purchase_refresh` 审计，流通结果仍然有效。

### 封面访问扩展点

馆藏接口返回 `cover_url`、`cover_placeholder`、`cover_status`。当前尚未接入华为云 OBS，
统一返回占位标识；角色 B 完成 `DU-09` 后实现 `com.campus.library.service.AssetUrlSigner`
并注册为 Spring Bean 即可自动生效，无需改动馆藏代码。
