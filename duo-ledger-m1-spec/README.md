# 双人自动记账系统 · M1 契约交付包（Cloudflare Full + 80端口共存版）

本压缩包为第一阶段（M1）的**前后端接口契约与后端开发蓝图**，已针对你的实际部署环境定稿：

- **技术路线**：原生 Android（Kotlin）+ Windows PWA 网页看板 + Python FastAPI + PostgreSQL 16 + Docker Compose + Caddy 2
- **域名与 HTTPS**：域名 `example.com` 托管于 Cloudflare，SSL/TLS 使用 **`Full（完全）`** 模式；Docker 仅监听 `443` 端口，**不占用 VPS 现有的 `80` 端口静态网页**
- **双人规则**：默认互相可见，每笔记录标注消费成员，支持按人筛选；一期纯人民币（`CNY`），底层预留多币种字段
- **分类策略**：本地规则优先 + 低成本大模型兜底（严格脱敏，仅传商户名与金额，不传卡号和原始短信）
- **优先适配渠道**：微信支付、支付宝、中国农业银行、中国建设银行、招商银行、福建农信银行
- **目标机型**：OPPO（ColorOS）与 荣耀（MagicOS）

## 目录结构

```text
duo-ledger-m1-spec/
├── README.md                  # 本说明文件、Cloudflare 设置与给 Codex 的启动提示词
├── CODEX_BACKEND_SPEC.md      # 给 Codex 的完整后端架构、去重、解析与无冲突部署规范
├── docs/
│   └── openapi.yaml           # 前后端唯一对齐的 OpenAPI 3.1 接口契约
├── db/
│   └── schema.sql             # PostgreSQL 16 完整建表脚本与默认分类初始化
└── tests/
    └── sample_events.json     # 覆盖 6 大渠道及跨渠道去重场景的测试样本
```

## 你现在需要做的 2 步

### 第 1 步：Cloudflare 后台确认（1 分钟）
1. 进入 Cloudflare → `example.com` → **SSL/TLS → 概述**，将加密模式改为 **`Full（完全）`**。
2. **避免影响原有静态网页的建议**：
   - 如果你希望保留原来的静态展示页，建议在 Cloudflare DNS 新增一条 A 记录：`ledger` → 你的 VPS IP（开启橙云代理），用 `https://ledger.example.com` 专门跑记账系统。
   - 如果打算直接用主域名跑记账系统，`.env` 里将 `APP_DOMAIN` 设为 `example.com` 即可（`www.example.com` 会自动跳转到主域名）。

### 第 2 步：把本目录直接交给 Codex 开发后端
把解压后的 `duo-ledger-m1-spec` 文件夹放进本地项目根目录，复制下面这段话发给 Codex 即可启动 M2 后端开发：

> 请阅读 `duo-ledger-m1-spec/CODEX_BACKEND_SPEC.md`、`docs/openapi.yaml`、`db/schema.sql` 和 `tests/sample_events.json`。严格按照 OpenAPI 契约和数据库表结构，使用 Python 3.12 + FastAPI + SQLAlchemy 2.0 (async) + PostgreSQL 16 实现 `backend/` 服务，并生成 `docker-compose.yml` 和 `Caddyfile`。注意：我的域名 `example.com` 托管在 Cloudflare 且已设为 `Full` 模式，VPS 的 `80` 端口已部署了其他静态网页，因此 `docker-compose.yml` 严禁占用 `80` 端口，Caddy 必须启用 `auto_https disable_redirects` 与 `tls internal` 且仅映射 `443:443`（如果宿主机 443 也被占用，请改用宿主机反代方案）。完成后请基于 `tests/sample_events.json` 编写并通过全部 `pytest` 自动化测试。

后端跑通并部署到 VPS 后，告诉我一声，我将基于同一份 `docs/openapi.yaml` 为你生成 **M3 Android 客户端工程** 和 **M4 Windows 桌面看板**。
