# DuoLedger 后端

服务使用 Python 3.12、FastAPI、SQLAlchemy 2.0 asyncpg 和 PostgreSQL 16。Alembic 首次启动应用契约包内的 `db/schema.sql`，随后由引导脚本创建两个固定账户。API 健康检查位于 `/api/v1/health`，交互式文档位于 `/api/docs`，原始 OpenAPI 契约位于 `/api/openapi.json`。

## VPS 部署

保留 `backend` 和 `duo-ledger-m1-spec` 的同级目录结构。进入 `backend`，把 `.env.example` 复制为 `.env`，填写 PostgreSQL 密码、至少 32 字符的随机 `JWT_SECRET` 和两个账户各自至少 12 字符的初始密码。首次创建后，引导脚本保留已存在账户的密码哈希和显示名。更改 `.env` 中的初始密码只对尚未创建的账户生效。

默认使用 `ledger.example.com`。在 Cloudflare 将该主机名代理到 VPS，SSL/TLS 继续使用 **Full**。如需把该子域名的 HTTP 流量跳转到 HTTPS，请为该主机名单独创建 Cloudflare 重定向规则。`WEB_ROOT` 可指向 PWA 构建目录，默认使用 `backend/web`。默认配置也为 `www.<APP_DOMAIN>` 提供跳转，使用该别名需要相应的 DNS 记录与边缘证书。

在 VPS 检查 TCP 443 的监听情况。

```bash
sudo ss -H -ltn 'sport = :443'
```

### 443 空闲

```bash
docker compose up -d --build
curl --fail https://ledger.example.com/api/v1/health
```

默认 Compose 的唯一宿主机端口映射是 Caddy 的 `443:443`。Caddy 使用 `auto_https disable_redirects` 和 `tls internal`。Cloudflare Full 支持源站的自签名证书。API 和数据库通过 Docker 网络通信。

### 443 已由宿主机反代占用

如果此前已启动本项目的容器版 Caddy，先运行 `docker compose stop caddy`。然后使用覆盖文件启动 PostgreSQL 和 API。

```bash
docker compose -f docker-compose.yml -f docker-compose.host-proxy.yml up -d --build
curl --fail http://127.0.0.1:18080/api/v1/health
```

覆盖文件将 Caddy 设为可选服务，并把 API 绑定到 `127.0.0.1:18080`。宿主机 Nginx 可加载 `deploy/nginx-ledger.conf`，将 `server_name`、证书路径和静态目录按现有配置调整后执行 `nginx -t` 并重新加载。若宿主机运行 Caddy，可把本项目 Caddyfile 中的站点块并入现有配置，将上游改为 `127.0.0.1:18080`、静态根目录改为 PWA 构建目录，并沿用宿主机的全局选项和 443 监听。两套反代中的 Cloudflare 信任网段应随 [Cloudflare 公布的网段](https://www.cloudflare.com/ips/) 更新。

## 数据与备份

- 上报以客户端 `captured_at` 为流水时间。日期筛选和统计按 `Asia/Shanghai` 的本地自然日计算，包含 `end_date` 当天。日趋势使用 `YYYY-MM-DD`，月趋势使用 `YYYY-MM`，没有流水的区间填零。
- 只有配置 `LLM_API_KEY` 才会在本地规则未命中时异步请求分类。可通过 `LLM_BASE_URL` 和 `LLM_MODEL` 指定兼容服务。入账先保存本地分类，分类请求失败或超时保留本地结果。
- `scripts/backup.sh` 使用 `pg_dump` 将自定义格式的备份写入 `backend/backups`。可用 `DUOLEDGER_BACKUP_DIR` 指定目录。备份成功后清理满 14 天的旧文件。将下面一行加入具备 Docker 权限的用户的 crontab，执行时间按该 VPS 的 cron 时区计算。

```cron
0 3 * * * /bin/sh /path/to/project/backend/scripts/backup.sh
```

## pytest 验证

套件使用真实的 PostgreSQL 16，测试账户需要创建数据库的权限。每个集成测试创建、迁移并清理独立数据库。可使用以下命令启动测试实例，再从 `backend` 运行套件。

```bash
docker run --rm -d --name duoledger-test-pg \
  -e POSTGRES_PASSWORD=duoledger-test -p 127.0.0.1:15432:5432 postgres:16
export TEST_DATABASE_URL=postgresql+asyncpg://postgres:duoledger-test@127.0.0.1:15432/postgres
uv run --locked pytest -q
docker stop duoledger-test-pg
```

在 PowerShell 中使用 `$env:TEST_DATABASE_URL = 'postgresql+asyncpg://postgres:duoledger-test@127.0.0.1:15432/postgres'` 设置连接地址。
