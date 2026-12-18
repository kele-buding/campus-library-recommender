# 校园图书借阅行为分析与推荐系统（项目 17）

基于 Java、Spring Boot 3、MyBatis-Plus、Flyway 和 PostgreSQL 的校园图书借阅分析与推荐系统，含 Web 页面与云函数。本地可用 H2 快速启动。

[交付验收记录](docs/交付验收记录.md) · [14 组进阶对照](docs/进阶功能对照核对表.md) · [组员初始化与真实云操作指南](docs/剩余操作指南.md)

**本地快速启动**　解压完整交付包，使用 JDK 21，在解压目录的新终端执行以下命令。使用未设置外部数据库及云凭据的环境。打开[登录页](http://127.0.0.1:8080/login.html)，用 `a1` 和演示密码 `CampusLib#2026` 登录。按 Ctrl+C 停止。数据留存在本目录的 `data/`。

```bash
java -jar campus-library.jar --seed --server.address=127.0.0.1 --spring.h2.console.enabled=false
```

源码包需先按第 1 至 3 节构建。默认使用模拟云，真实 OBS 和 FunctionGraph 分别配置。验收环境为 macOS 27.2.1，Chrome 158、Edge 159、Safari 27.2、Firefox 162 各通过 35 项检查。详细版本、测试方法及边界见[验收记录](docs/交付验收记录.md)。

## 1. 环境要求

- JDK 21（编译和测试均使用此版本。JDK 27 与当前测试依赖 Byte Buddy 存在兼容问题）
- Apache Maven 3.9+
- 数据库：
  - **本地快速开发（默认 `h2`）**：零配置，自动在 `./data/campus_library` 创建本地文件库
  - **目标部署与并发验收（`postgres`）**：通过 Docker Compose 启动 PostgreSQL 16

先用 `java -version` 和 `mvn -v` 确认两者都使用 JDK 21。首次在项目根目录执行 `mvn package` 会解析依赖、运行测试并构建可执行 JAR。云函数本地测试及第四周压测脚本使用 Python 3.9+ 标准库。

## 2. 环境配置

```bash
# 复制环境变量模板（真实云密钥写入 .env，严禁提交到 Git）
test -f .env || cp .env.example .env
```

Compose 会读取根目录的 `.env`，Spring Boot 默认读取进程环境。若修改了数据库参数，需同时导出对应环境变量，或按下方命令显式导入模板。默认连接本地 H2 文件库，两边的数据不会自动迁移。模板的本地演示口令只用于隔离实验环境。切换到 PostgreSQL 可执行以下命令。

```bash
docker compose up -d --wait postgres
export SPRING_CONFIG_IMPORT='optional:file:.env[.properties]'
export SPRING_PROFILES_ACTIVE=postgres
```

## 3. 启动项目与装载初始化数据（DU-10 / 第 13.1 节样例）

启动时 Flyway 会按序执行当前数据库尚未应用的迁移（V1–V4）。可通过启动参数装载课程标准初始化数据：

```bash
# 启动并自动装载初始化数据（幂等，重复执行不会产生重复数据或库存漂移）
mvn spring-boot:run -Dspring-boot.run.arguments="--seed"

# 清空当前演示库并重置为第 13.1 节标准样例（用于 SIM-01 ~ SIM-11 独立对照验证）
mvn spring-boot:run -Dspring-boot.run.arguments="--seed-reset"
```

访问 [登录页](http://127.0.0.1:8080/login.html) 进入系统。部署包可在解压目录执行 `java -jar campus-library.jar --seed`。从源码构建时使用 `java -jar target/campus-library-recommender-0.1.0-SNAPSHOT.jar --seed`。请勿对保留数据的数据库执行 `--seed-reset`。

启动后访问健康检查接口验证运行状态：
- 健康检查：`http://127.0.0.1:8080/health`
- H2 数据库控制台（仅 `h2` 模式）：`http://127.0.0.1:8080/h2-console`

### 在网页上恢复初始演示数据

1. 在本机使用 `--seed` 启动项目，保留默认的 H2 演示库、模拟业务日期和模拟云函数。用演示馆员 `librarian` 登录，打开「演示控制台」。
2. 点「恢复初始演示数据」，核对影响范围，再点「确认恢复」。点「取消」或按 Esc 不会改动数据。
3. 刷新其他演示窗口。核对业务日 2026-11-20 和 115 号《人工智能概论》可借 1 册、3 人预约。采购员点「刷新建议」，计算完成后应为 2 本。

**确认会重置整个演示库。** 初始的 2 个专业、9 个账号及演示密码、15 种图书、17 条借阅和 3 条预约都会恢复。演示期间新增的账号、书目、素材关联、提醒、操作记录和推荐快照会被清除。OBS 对象与云调用额度不变。已经删除的云文件不会自动补回。

标准账号在仍启用且登录名、角色未变时保留会话。新增账号的旧会话会失效。若提示有其他操作正在进行，请等该操作完成再试。

恢复入口只对本机访问且使用 `--seed` 或 `--seed-reset` 启动的已登记样例库开放。关闭模拟时钟、切换到真实云函数或 PostgreSQL 时禁用。正式运行请省略这两个启动参数。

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

使用独立终端执行。测试会重置样例，务必避免继承真实库连接参数、云配置和 `SPRING_CONFIG_IMPORT`。

```bash
mvn test
```

### PostgreSQL 16 初始化验收（B-W1-1 / INIT-01）

每名组员在项目根目录执行以下命令。脚本使用本机 Docker 创建独立的 PostgreSQL 16 容器，随机分配回环端口并在结束时释放。末行应有 `cleanup=OK PASS`。运行全套回归并打包时去掉 `--init-only`。

```bash
docker pull postgres:16-alpine
python3 -B scripts/verify_postgres.py --init-only
```

也可以按下述步骤在 Compose 中手动运行。首次验收时创建专用数据库 `campus_library_init01`，后续复跑可复用。初始化测试会重置目标库的数据。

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

### 第四周抢借与重启验收（A-W4-1 / LOAN-02 / OPS-02）

`mvn -Dtest=RoleAWeek4AcceptanceTest test` 在 H2 测试环境跑三轮。要在上面的 PostgreSQL 专用测试库复测，可把 INIT-01 命令中的 `-Dtest=...` 换成 `-Dtest=RoleAWeek4AcceptanceTest`，保留全部数据库参数。去掉该选项并把 `test` 换成 `package` 可在专用库跑全量回归和打包。

下面的脚本另建一次性 PostgreSQL 16 容器，应用与数据库只监听本机随机端口。请使用本机 Docker 引擎。脚本不连接 Compose 现有库，关闭真实云调用，退出时释放临时容器。首次运行前准备好镜像。

```bash
docker pull postgres:16-alpine
mvn package
python3 -B scripts/verify_last_copy.py target/campus-library-recommender-0.1.0-SNAPSHOT.jar
python3 -B scripts/verify_backup_restore.py target/campus-library-recommender-0.1.0-SNAPSHOT.jar
```

使用完整交付包时，可跳过 Maven 构建并将上述两个脚本的 JAR 路径换成 `campus-library.jar`。`verify_backup_restore.py` 在单独的临时容器完成备份、异库恢复、数据摘要与序列比对、回执重放和归还，成功时输出 `cleanup=OK PASS`，不保留样例备份。

`verify_last_copy.py` 使用 10 个独立学生会话，分两档各抢借 10 轮。每轮 1 笔成功、9 笔库存不足，重放不重复扣减。最后保持在借状态重启应用，重新登录、核对回执和库存并归还。全部检查通过时末行显示 `deadlocks_after=0 PASS`。本机压测只覆盖 HTTP 和数据库。浏览器、真实云及团队交付进度见[交付验收记录](docs/交付验收记录.md)。

## 5. 已实现 REST 接口（第 1—3 周）

| 方法 | 路径 | 允许角色 | 说明 |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/auth/csrf` | 公开 | 取得当前会话的 `csrf_token` |
| `POST` | `/api/auth/login` | 公开 | 四角色登录 |
| `GET` | `/api/admin/demo/reset` | 演示馆员 | 检查本机演示数据恢复入口是否可用 |
| `POST` | `/api/admin/demo/reset` | 演示馆员 | 需会话、CSRF 令牌和 `{"confirm":true}`，恢复整个本地样例库 |
| `GET` | `/api/auth/me` | 四种已登录角色 | 查看当前会话 |
| `POST` | `/api/auth/logout` | 持会话的客户端 | 退出并注销会话 |
| `GET` | `/api/books` | 学生、图书馆管理员 | 馆藏检索：`keyword`/`category`/`page`/`size`（默认 20、上限 50） |
| `POST` | `/api/books` | 图书馆管理员 | 新书登记，初始可借量等于馆藏总数、`version=1` |
| `POST` | `/api/books/{bookId}/assets` | 图书馆管理员 | 上传封面或附件到 OBS，返回素材元数据与 `asset_id` |
| `GET` | `/api/books/{bookId}/assets` | 学生、图书馆管理员 | 列出该书目的封面和附件元数据 |
| `GET` | `/api/books/{bookId}/assets/{assetId}/access` | 学生、图书馆管理员 | 获取私有对象的 300 秒 GET 临时链接和过期时间 |
| `DELETE` | `/api/books/{bookId}/assets/{assetId}` | 图书馆管理员 | 删除私有对象和对应元数据，成功返回 `204` |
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
| `POST` | `/api/admin/reminders/trigger` | 图书馆管理员，须开启实验时钟 | 手动触发，返回本次处理数 `accepted_count`，重复触发不会新增重复记录 |
| `GET` | `/api/purchase/suggestions` | 采购员 | 按书目返回 `book_id`、`version`、`suggested_qty`、`computed_at` 和 `sync_state`，状态为 `ok`、`pending_sync` 或 `unavailable` |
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

借出、归还、预约和取消成功提交后，后台按当前书目版本计算采购建议。采购页刷新也会请求缺少结果的版本。云调用最多等待 2 秒，失败后页面显示「暂不可用」。流通结果仍然有效，迟到的旧版本结果会丢弃。

### FunctionGraph（DU-06 / DU-07）

默认 `HUAWEI_CLOUD_MOCK=true`。启动并装载演示数据后，可以用采购员查看 115 号书的建议量，使用学生账号借出及归还，分别刷新采购页核对 **2 → 3 → 2**。图书馆管理员可在「演示控制台」设置业务日为 `2026-11-20` 并手动触发提醒。重复触发会复用同一借阅的提醒记录。学生页以服务端业务日期计算逾期和将到期状态，恢复真实日期后继续正常高亮。

本地测试运行 `mvn test` 与 `python3 -B -m unittest discover -s cloud/functiongraph -v`。使用部署包可直接运行 `java -jar campus-library.jar --seed`。如需持久化使用 PostgreSQL，先配置 `SPRING_PROFILES_ACTIVE=postgres` 和 PostgreSQL 连接参数。

在全新样例上可以运行 `python3 -B scripts/verify_functiongraph.py --port 8080 --allow-mock` 演练采购和手动提醒。脚本会留下已归还的借阅和提醒记录。真实环境须先按[操作指南](docs/剩余操作指南.md)核对免费额度、回调和独立测试库。

真实部署使用同一份 Python 源码创建采购和提醒两个 FunctionGraph **事件函数**。可将 `cloud/functiongraph/index.py` 压缩到 ZIP 根目录，也可直接使用部署包内的 `functiongraph.zip`，两个入口均为 `index.handler`。后端配置 `HUAWEI_CLOUD_MOCK=false`、`HUAWEI_CLOUD_REGION`、`HUAWEI_FG_PROJECT_ID`、两个函数的 URN 和具有同步调用权限的 `HUAWEI_FG_AK` / `HUAWEI_FG_SK`。临时凭据还需配置 `HUAWEI_FG_SECURITY_TOKEN`。 [同步执行函数](https://support.huaweicloud.com/api-functiongraph/functiongraph_06_0125.html)

提醒函数环境变量设置 `REMINDER_CALLBACK_BASE_URL` 为云端可访问的应用 HTTPS 基地址。提醒函数和应用均设置同一随机值 `CLOUD_CALLBACK_TOKEN`，HTTPS 入口允许访问 `/api/internal/reminders/candidates` 与 `/api/internal/reminders/marks`。先核对手动触发，再给提醒函数配置定时触发器，表达式为 `CRON_TZ=Asia/Shanghai 0 10 0 * * *`。 [FunctionGraph 定时触发器](https://support.huaweicloud.com/intl/en-us/usermanual-functiongraph/functiongraph_01_0207.html)

从旧版本升级时，应用和函数都需要配置新的随机 `CLOUD_CALLBACK_TOKEN`。旧模板占位值已禁用。到期提醒由 FunctionGraph 定时触发，应用不再额外运行本地定时任务。手工触发使用 `POST /api/admin/reminders/trigger`，实验时钟使用 `/api/admin/clock`。

应用按北京时间自然月将调用数记录在数据库中。采购和手动提醒在发起真实云调用前扣减，云定时触发在查询候选时计入额度。访问 `/health` 可查看 `cloud` 下的 `monthly_limit`、`used`、`remaining` 和 `exhausted`。这些字段反映应用预算，实际可用额度以云账户为准。重置样例不会清零用量。验证结束或账户余量不足时须在 FunctionGraph 控制台暂停定时触发器。

Flyway V4 为采购建议增加来源标识。旧版无来源的缓存按模拟结果处理。切换到真实云模式后，采购页会按当前版本重新请求建议，联调前请先设置 `CLOUD_MONTHLY_BUDGET_LIMIT` 并核实剩余额度。

### 华为云 OBS（DU-09）

1. 在华为云 OBS 控制台选择私有桶，记录桶名和区域 Endpoint。以华北-北京四为例，填 `https://obs.cn-north-4.myhuaweicloud.com`。Bucket 单独填写纯桶名，桶名不含英文句点。验收可使用未开启多版本的测试桶。 [创建桶指南](https://support.huaweicloud.com/usermanual-obs/zh-cn_topic_0045829088.html)
2. 为专用 IAM 用户开启编程访问。使用新版 IAM 身份策略时，将授予资源设为 `obs:*:*:object:<桶名>/private/books/*`，动作设为 `obs:object:putObject`、`obs:object:getObject`、`obs:object:deleteObject`，再为该用户创建访问密钥。 [OBS 身份策略](https://support.huaweicloud.com/usermanual-obs/obs_03_0154.html) · [访问密钥指南](https://support.huaweicloud.com/api-obs/obs_04_0116.html)
3. 通过环境变量设置以下配置。本机也可以把这些键值写入已被 Git 忽略的 `.env.local`，将文件权限设为 `600`，再按下方命令让 Spring 加载。永久访问密钥留空安全令牌，临时访问密钥填入对应令牌。

```dotenv
HUAWEI_OBS_ENABLED=true
HUAWEI_OBS_ENDPOINT=https://obs.cn-north-4.myhuaweicloud.com
HUAWEI_OBS_BUCKET=
HUAWEI_CLOUD_AK=
HUAWEI_CLOUD_SK=
HUAWEI_CLOUD_SECURITY_TOKEN=
```

```bash
SPRING_CONFIG_IMPORT='optional:file:.env.local[.properties]' \
  mvn spring-boot:run -Dspring-boot.run.arguments=--seed
```

上传使用 `multipart/form-data`，表单字段为 `file` 和 `kind`。封面用 `kind=cover`，支持 PNG、JPEG，默认上限 2 MiB。附件用 `kind=attachment`，支持 PDF，默认上限 10 MiB。服务端按文件头判断类型。上传及删除使用图书馆管理员会话和 `X-CSRF-Token`。可用 `HUAWEI_OBS_MAX_COVER_SIZE`、`HUAWEI_OBS_MAX_ATTACHMENT_SIZE`、`HUAWEI_OBS_MAX_REQUEST_SIZE` 设置大小，HTTP 表单请求上限需要容纳文件与表单开销。

封面上传成功即更新馆藏当前封面。之前上传的封面仍可从素材列表访问或删除。删除当前封面后会显示占位图。馆藏继续返回 `cover_url`、`cover_placeholder`、`cover_status`。学生和管理员可通过对应书目、素材编号获取临时地址。到期后重新请求即可签发新地址。

新书登记可同时上传选填文件。书目登记后若有文件上传失败，可重试该文件。已有书目可从馆藏列表的「文件」入口访问或管理。

`--seed` 会写入演示素材元数据。启用 OBS 后，在未开启多版本的演示桶使用 `--seed-obs-demo`，可生成并上传 101–115 号书的演示封面和 101 号书的示例 PDF。重复运行会保留桶中已有的同键对象。首次部署可一次执行这两个选项。

```bash
SPRING_CONFIG_IMPORT='optional:file:.env.local[.properties]' \
  mvn spring-boot:run '-Dspring-boot.run.arguments=--seed --seed-obs-demo'
```

未部署的种子封面显示占位图。浏览器直接打开 OBS 默认域名中的链接时，OBS 会按下载处理文件。 [OBS 对象预览规则](https://support.huaweicloud.com/obs_faq/obs_03_0087.html)

本地回归运行 `mvn test`。真实桶验收使用项目 API 上传、读取和删除临时测试对象。若需完整验证旧链接过期后拒绝访问、重新签发后恢复，可额外设置 `RUN_OBS_CLOUD_EXPIRY_TEST=true`，约需等待 5 分钟。

```bash
RUN_OBS_CLOUD_TEST=true \
  SPRING_CONFIG_IMPORT='optional:file:.env.local[.properties]' \
  mvn -Dtest=ObsCloudAcceptanceTest test
```

## 6. 前端页面与演示路径（角色 D）

浏览器直接访问 `http://127.0.0.1:8080/login.html`，登录后按角色显示各自导航。

| 页面 | 允许角色 | 内容 |
| :--- | :--- | :--- |
| `catalog.html` | 学生、图书馆管理员 | 馆藏检索、借出/预约（学生）、新书登记入口、封面/附件素材 |
| `my-loans.html` | 学生 | 我的借阅与预约；按服务端业务日期显示“已逾期”（红）与“即将到期 ≤3 天”（黄） |
| `recommend.html` | 学生 | 专业推荐（按本专业借阅次数） |
| `similar.html` | 学生 | 相似借阅推荐，含书号、可借数量、支持人数、最大共同数、展开依据、按快照导出 CSV 和重新查询 |
| `book-new.html` | 图书馆管理员 | 新书登记，可选上传封面/附件 |
| `proxy-loans.html` | 图书馆管理员 | 选定学生代办借出、代归还 |
| `ranking.html` | 图书馆管理员 | 借阅榜 Top 10 |
| `demo.html` | 图书馆管理员 | 模拟业务日期、恢复真实日期、手动触发到期提醒。演示馆员还可恢复初始演示数据 |
| `purchase.html` | 采购员 | 仅列正缺口，保留待同步和暂不可用状态。无正缺口时显示暂无采购建议 |
| `accounts.html` | 系统管理员 | 账号与专业维护 |
| `index.html` | 已登录角色 | 按角色自动跳转首页 |

### 5 分钟页面检查

使用全新样例，切换角色前先退出当前账号。

1. `librarian` 在演示控制台确认模拟日期为 `2026-11-20`。
2. 依次打开各学生的「我的借阅与预约」。`a1` 还剩 3 天（黄），`a2` 还剩 4 天（普通），`a3` 逾期 1 天（红），`a4` 当天到期（黄）。
3. `a1` 打开专业推荐，确认 104 显示「0（不可借）」。打开相似推荐，核对书号 103、105、106，展开 103 查看 A2《软件工程导论》和 A3《离散数学》。下载 CSV 后点击「重新查询」，核对快照编号已变化。
4. `buyer` 打开采购建议。同步完成后应只列 115，采购量为 2。若用 `a1` 借出并归还，分别刷新采购页，采购量应从 2 变为 3 再回到 2。
5. 测完后可由管理员恢复真实日期，高亮会按新业务日重算。如需继续核对课程样例，保持模拟日不变。

[交付验收记录](docs/交付验收记录.md)提供当前结果和证据。角色 D 的[第三周记录](docs/角色D-第3周完成说明.md)、[第四周记录](docs/角色D-第4周完成说明.md)保留各阶段环境与结果。
