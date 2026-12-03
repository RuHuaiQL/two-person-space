# DuoLedger 后端开发规范（交予 Codex 实现）

## 1. 项目定位与技术栈

本项目是一个仅供 2 名固定成员使用的私人生活助手，第一阶段聚焦**全自动记账（MVP）**，但底层按“通用空间底座 + 可插拔业务模块”设计，以便后续新增纪念日、共享待办、预算等模块。

- **语言与框架**：Python 3.12 + FastAPI + Pydantic v2
- **ORM 与迁移**：SQLAlchemy 2.0 (asyncpg) + Alembic
- **数据库**：PostgreSQL 16（所有金额统一使用整数 `BIGINT` 存分 `amount_cents`，严禁使用浮点数）
- **鉴权**：JWT（Access Token 7 天 + Refresh Token 30 天，双人账号由初始化脚本或 `.env` 引导创建，不开放公网注册）
- **部署与 HTTPS**：Docker Compose + Caddy 2（配合 Cloudflare `Full` 模式，不占用宿主机 80 端口）

## 2. 推荐后端目录结构

```text
backend/
├── app/
│   ├── main.py                 # FastAPI 入口、CORS、全局异常处理
│   ├── core/
│   │   ├── config.py           # Pydantic Settings 读取 .env
│   │   ├── database.py         # AsyncSession 管理
│   │   └── security.py         # 密码哈希 (argon2/bcrypt) 与 JWT
│   ├── models/                 # SQLAlchemy 模型（严格对应 db/schema.sql）
│   ├── schemas/                # Pydantic 请求/响应模型（严格对应 docs/openapi.yaml）
│   ├── api/v1/
│   │   ├── auth.py             # /api/v1/auth/*
│   │   ├── health.py           # /api/v1/health
│   │   └── ledger.py           # /api/v1/ledger/*
│   └── services/
│       ├── parser/
│       │   ├── base.py         # 统一 ParsedTransaction 结构
│       │   ├── wechat.py       # 微信支付通知解析
│       │   ├── alipay.py       # 支付宝通知解析
│       │   ├── banks.py        # 农行 / 建行 / 招行 / 福建农信 短信与通知解析
│       │   └── engine.py       # 渠道路由 + 内部转账识别
│       ├── deduplicator.py     # 15~30 秒跨渠道去重合并引擎
│       ├── categorizer.py      # 本地关键词规则 + 脱敏 AI 兜底分类
│       └── stats.py            # 月度汇总、趋势图与 UTF-8 BOM CSV 导出
├── alembic/                    # 数据库迁移脚本
├── tests/                      # pytest 测试（必须覆盖 sample_events.json）
├── Dockerfile
├── docker-compose.yml
├── Caddyfile
└── .env.example
```

## 3. 核心业务逻辑规范

### 3.1 幂等性与原始留痕（Raw Event First）
1. 客户端上报的每条通知或短信都必须携带设备生成的唯一 `client_event_id`（UUID）。
2. 入库 `raw_events` 时依据 `(user_id, client_event_id)` 唯一约束做幂等处理：若已存在，直接返回该事件已关联的结果，避免 Android 断网重传导致重复入账。
3. 无论是否解析成功或被判定为非交易短信（如验证码、营销短信），都在 `raw_events` 中记录 `parse_status`（`parsed` / `merged` / `ignored` / `failed`），便于后续排查漏记和规则升级后重跑。

### 3.2 六大优先渠道解析规则
解析引擎返回标准对象：`amount_cents`、`direction`（`expense` / `income` / `transfer`）、`merchant`、`account_name`、`card_last4`、`occurred_at`。

| 渠道标识 | 常见包名 / 短信特征 | 解析要点 |
| :--- | :--- | :--- |
| `wechat` | `com.tencent.mm`（标题含“微信支付”） | 提取支付金额与商户名（如“向XX付款XX元”“已支付XX元”）；区分“微信支付收款”为 `income`，“零钱提现/信用卡还款”为 `transfer`。 |
| `alipay` | `com.eg.android.AlipayGphone` | 提取“你向XX付款XX元”“交易成功，支出XX元”；区分“余额宝转入/花呗还款/信用卡还款”为 `transfer`。 |
| `abc` | 短信含 `【中国农业银行】` 或 `95599` | 提取尾号、消费/支取/转出（`expense`）或转入/收入（`income`）及金额。 |
| `ccb` | 短信含 `【建设银行】` 或 `95533` | 提取尾号、消费/支出/扣款（`expense`）或工资/存入/收入（`income`）及金额。 |
| `cmb` | 短信含 `【招商银行】` 或 `95555` | 提取尾号、快捷支付/消费/扣款（`expense`）或入账/转入（`income`）及金额。 |
| `fjnx` | 短信含 `【福建农信】`、`【福建农村信用社】` 或 `96336` | 提取尾号、消费/支取/微信财付通/支付宝扣款（`expense`）或存入/转入（`income`）及金额。 |

**非交易过滤**：凡包含“验证码”“动态密码”“营销”“退订”“余额不足提醒”且无实际动账关键词的文本，直接标记 `parse_status = 'ignored'`，不生成交易流水。

### 3.3 跨渠道 30 秒去重合并算法（关键）
场景：用户使用微信或支付宝绑定银行卡付款时，手机会在数秒内先后收到“微信支付通知”和“银行扣款短信”。

1. 触发条件：在 `transactions` 表中查找满足以下全部条件的已有记录：
   - `user_id` 相同
   - `amount_cents` 相同
   - `direction` 相同
   - `ABS(EXTRACT(EPOCH FROM (occurred_at - new_event.occurred_at))) <= 30`
   - `is_ignored = FALSE`
   - 新事件的 `source_type` 或 `source_channel` 与已关联渠道不同（例如已有 `wechat`，新来 `cmb` 短信）
2. 合并规则（**信息互补，绝不新建第二条流水**）：
   - 将新 `raw_event` 的 `transaction_id` 指向已存在的 `transaction.id`，标记该 `raw_event.parse_status = 'merged'`。
   - **商户名优先取微信/支付宝**（因为银行短信通常只写“财付通”或“支付宝”，没有具体店名）。
   - **银行卡信息优先取银行短信**（补充 `account_name` 如“招商银行(4321)”和 `card_last4`）。
   - 将新渠道追加写入 `transactions.source_channels`（JSONB 数组去重），并在需要时重新触发分类（例如原本先到银行短信没商户名，后到微信通知补齐了商户名）。

### 3.4 规则优先 + 脱敏 AI 兜底分类
1. **第一层（本地规则）**：根据 `merchant` 关键词映射表（可存在数据库或 JSON 配置中）匹配默认分类。例如：美团/饿了么/瑞幸/星巴克/餐馆 → `餐饮`；滴滴/地铁/高铁/加油 → `交通`；京东/淘宝/拼多多 → `购物`。
2. **第二层（低成本 AI 兜底）**：仅当本地规则未命中且 `LLM_API_KEY` 已配置时触发。
   - **严格隐私脱敏**：发给 OpenAI 兼容接口的 Prompt **只能包含** `{merchant, amount_yuan, direction, allowed_categories}`。**严禁**传入原始短信全文、银行卡尾号、账户余额或手机号。
   - 请求超时设为 `5s`，失败或返回非法分类时静默降级为 `其他`，绝不阻塞记账入库。

## 4. VPS 部署规范（Cloudflare `Full` 模式 + 避开现有 80 端口）

### 4.1 关键约束
- 域名 `example.com`（推荐记账子域名 `ledger.example.com`，也可直接用主域名）托管于 Cloudflare，SSL/TLS 已设为 **`Full（完全）`** 模式。
- **VPS 的 80 端口已运行用户原有的静态展示网页，严禁在 `docker-compose.yml` 中映射 `80:80`！**
- Uvicorn 启动命令必须携带 `--proxy-headers --forwarded-allow-ips="*"`，正确识别 Cloudflare 与反向代理传入的 `X-Forwarded-Proto` 和客户端真实 IP。

### 4.2 情况 A：VPS 443 端口空闲（默认推荐）
`docker-compose.yml` 包含 `postgres`、`api`、`caddy` 三个服务，其中 `caddy` **只映射 `443:443`**（绝不绑定 80 端口）：

```caddy
{
    auto_https disable_redirects
}

https://www.{$APP_DOMAIN} {
    tls internal
    redir https://{$APP_DOMAIN}{uri} permanent
}

https://{$APP_DOMAIN} {
    tls internal
    handle /api/* {
        reverse_proxy api:8000
    }
    handle {
        root * /srv/web
        try_files {path} /index.html
        file_server
    }
}
```

- 说明：`auto_https disable_redirects` + 显式 `https://` 确保 Caddy 绝不监听 80 端口；`tls internal` 自动签发源站自签名证书，与 Cloudflare `Full` 模式无缝配合，实现浏览器 → Cloudflare → VPS 全程 HTTPS 加密且无重定向死循环。

### 4.3 情况 B：若宿主机 443 端口也已被现有 Nginx/Caddy 占用
如果部署前检查 `ss -tulpn | grep :443` 发现 443 已被占用：
- 不启动 Docker 内的 `caddy` 服务，改为将 `api` 仅绑定到本机回环地址 `127.0.0.1:18080:8000`。
- 在宿主机现有 Nginx 中新增一个虚拟主机配置，将 `/api/*` 反向代理到 `http://127.0.0.1:18080`，静态目录指向 Windows PWA 构建产物。

### 4.4 数据备份
- 提供每日凌晨 `pg_dump` 备份脚本（保留最近 14 天备份），保障双人账本数据安全。

## 5. M2 阶段验收标准

Codex 完成开发后，必须确保以下测试全部通过：
1. `pytest` 运行 `tests/sample_events.json` 中全部 8 条测试样本：
   - 微信通知 + 8 秒后到达的招商银行短信 → 合并为 **1 条**流水，商户名为微信里的具体商户，账户补充招商银行尾号。
   - 农行、建行、福建农信短信 → 各自准确解析金额、方向与卡尾号。
   - 信用卡还款通知 → 识别为 `transfer`（不计入月度支出总额）。
   - 银行验证码短信 → 标记为 `ignored`，不入流水表。
   - 相同 `client_event_id` 重复 POST 两次 → 严格幂等，只存在 1 条 `raw_events` 和 1 条 `transactions`。
2. `/api/v1/ledger/stats/summary` 返回的成员分项之和严格等于总支出，且自动排除 `transfer` 与 `is_ignored = true` 的记录。
3. `/api/v1/ledger/export.csv` 返回带 UTF-8 BOM 的 CSV 文件，Windows Excel 直接双击打开无乱码。
