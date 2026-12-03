# DuoLedger Windows 展示看板（PWA 免编译版）部署说明

本目录为**纯静态免编译版**前端，无需在 VPS 上安装 Node.js 或执行构建，直接放进 Caddy 托管的静态目录即可生效。

## 1. 部署到 VPS（可直接交给 Codex 执行）
把解压后的 `duo-ledger-web-pwa` 目录里的所有文件（`index.html`、`styles.css`、`app.js`、`manifest.webmanifest`、`sw.js`、`icons/`）复制到你 VPS 上 Caddy 挂载给 `/srv/web` 的目录中。

如果你希望让 Codex 帮你同步上去，直接发给 Codex：
> 请把 `duo-ledger-web-pwa/` 目录里的全部静态文件部署到 VPS 上 Caddy 对应 `/srv/web` 的挂载目录中，确保访问 `https://ledger.example.com/` 能打开看板页面且 `/api/v1/*` 依然正常反代。

## 2. 在 Windows 上固定为独立桌面软件（PWA）
1. 用 Windows 自带的 **Edge** 或 **Chrome** 浏览器打开 `https://ledger.example.com`。
2. 输入 Codex 初始化好的双人账号密码登录。
3. 点击浏览器地址栏最右侧的**“安装应用”图标**（Edge 提示“将此站点作为应用安装”）。
4. 安装完成后，勾选**“固定到任务栏”**和**“创建桌面快捷方式”**，以后双击就能像原生 Windows 软件一样独立窗口打开。

## 3. 已包含功能
- 双人总览与成员一键切换（全部成员 / 个人）
- 本月 / 上月 / 近 30 天 / 今年 / 自定义日期筛选
- 收支趋势图（按日/按月自动切换）与分类支出占比
- 流水明细检索、分页、修改分类/备注/忽略状态，以及一键导出 UTF-8 BOM CSV（Excel 直接打开无乱码）
- 左侧边栏已预留第二阶段拓展模块入口位
