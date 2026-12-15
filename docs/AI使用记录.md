# AI 使用记录

> 项目：校园图书借阅行为分析与推荐系统（项目 17）
> 记录角色：角色 D（前端页面与测试验收）
> 记录日期：2026-12-15
> 说明：以下 3 条为本角色在第三、四周任务中实际使用 AI 的记录，均包含人工核对与最终结果。

---

## 记录 1：相似推荐页面对接（D-W3-1）

**时间**：2026-12-15
**任务**：实现 `D-W3-1` 相似推荐查询页与同次快照 CSV 导出。

**使用的 AI 能力**：代码生成 + 接口契约核对。

**输入给 AI 的信息**：
- 角色 C 的接口契约：`GET /api/recommendations/similar` 返回 `snapshot_id`、`expires_at`、`items[]`（`book_id`/`title`/`available_count`/`support_count`/`max_overlap`/`evidence[]`），`GET /api/recommendations/similar/{snapshotId}/export` 返回 CSV；
- 现有前端约定：`app.js` 的 `PAGES` 结构、`api()`、`esc()`、`pickList()`、`NAV` 角色导航。

**AI 产出**：
- `similar.html` 页面结构（`data-page="similar"`、三个挂载点 `snapshot`/`export-box`/`list`）；
- `PAGES['similar']` 渲染函数：展示可借数量与支持人数，`<details>` 展开依据中的参照学生代号 `display_code` 与共同书名 `common_books[].title`；导出按钮固定使用本次查询的 `snapshot_id`；
- 空态与失败提示。

**人工核对**：
1. 逐字段对照 `RecommendationController` 与 `SimilarRecommendationService` 的返回结构，修正字段名；
2. 启动服务用 a1 实测返回 3 条（103/105/106），核对依据为 A2 软件工程导论、A3 离散数学；
3. 用 a1 的查询结果与同一 `snapshot_id` 导出的 CSV 做 5 列逐行比对，并确认 UTF-8 BOM、文件名含快照 id；
4. `node --check app.js` 语法检查通过。

**结果**：`similar.html` 与脚本提交（`b5c2915`）；实时页面/CSV 核对 10/10 通过，14 组用例全部通过。

---

## 记录 2：定位并恢复被覆盖的第二周前端（合并事故处理）

**时间**：2026-12-13
**背景**：同步后 `app.js` 从 908 行变为 530 行，第二周页面逻辑丢失。

**输入给 AI 的信息**：
- 当前 `app.js` 行数与 `git log -- src/main/resources/static/assets/app.js`；
- 提出的问题：“哪些提交改了这个文件、我的第二周内容是否还在历史里、如何只恢复前端文件”。

**AI 产出**：
- 定位覆盖提交为 `d477e66`（第三方合并），`14f6503` 为恢复点；
- 给出恢复命令 `git checkout 14f6503 -- static/assets/app.js static/assets/app.css static/index.html`（仅在获授权后执行）；
- 核对恢复后的函数清单（`PAGES.ranking`/`recommend`/`purchase`/`demo`/`daysLeft`/`friendlyError`/`pickList`）。

**人工核对**：
- 执行前确认只恢复 3 个前端文件，不触碰其他角色文件；
- 恢复后 `node --check` 通过，对比函数列表确认全部回来；
- 在临时可编译工作树（`14f6503`）上打包并验证 10 个页面全部 200；
- 提交说明中写明覆盖事故、恢复来源与“主线编译失败非前端原因”。

**结果**：恢复并推送 `0fb1db9`；后续合并中恢复的内容保留。

---

## 记录 3：编写并执行第三/四周端到端验证脚本

**时间**：2026-12-15
**任务**：`D-W3-2` 14 组对照验证 + `D-W4-1` 并发、降级、幂等、干净启动验证。

**输入给 AI 的信息**：
- 需要验证的项：SIM-01～SIM-11 / EXP-01～EXP-03；10 并发借 115；云端不可用降级；提醒重复触发幂等；干净环境一键启动；
- 后端约定：登录与写请求需 CSRF（`GET /api/auth/csrf` → 登录响应携带新 token → 写请求带 `X-CSRF-Token`）。

**AI 产出**：
- Python 验证脚本（会话 Cookie + CSRF 令牌、线程 Barrier 并发借出、页面数据与 CSV 逐行比对、`/health` 检查）；
- 用例判定规则与结果记录表。

**人工核对**：
1. 首次执行时错误地把 studentId 写死为 1–4，导致 4 个请求返回 `INVALID_STUDENT`；随后从 `GET /api/admin/accounts` 取真实 id 修正，重新得到“10 个有效请求仅 1 个成功”的结论；
2. 校验 AI 未在测试中改动后端代码，所有验证只读/调用公开接口；
3. 对“提醒幂等”的判定结合了 `ReminderAcceptanceTest`（4 项通过）而非只看 `accepted_count` 两次相同；
4. 对“OBS 过期重访”如实记录本机无真实桶凭证、无法执行真实桶验证，未伪造结果。

**结果**：`RoleCWeek3AcceptanceTest` 16 项通过；实时核对 10/10 通过；并发 1 成功/9 拒绝、无超借；云端不可用 1 秒内降级为 `unavailable`；干净环境 22.2 秒完成启动；记录写入 `docs/角色D-第3周完成说明.md`、`docs/角色D-第4周完成说明.md`。
