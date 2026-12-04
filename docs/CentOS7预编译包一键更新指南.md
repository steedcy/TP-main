# CentOS 7 预编译包一键更新指南

本指南适用于使用本机预编译部署包（`outputs/airport-ai-docker-prebuilt.tar.gz`）对 CentOS 7 测试服务器进行免依赖、全自动版本更新与仿真体拉起。

> **配套脚本与文档**：
> - 首次部署手册：[CentOS7测试环境Docker部署文档.md](./CentOS7测试环境Docker部署文档.md)
> - 本机预编译打包脚本：[scripts/package-docker-prebuilt.ps1](../scripts/package-docker-prebuilt.ps1)
> - 服务器一键更新脚本：[scripts/docker-update.sh](../scripts/docker-update.sh)
> - 仿真体批量拉起脚本：[scripts/docker-start-simulators.sh](../scripts/docker-start-simulators.sh)

## 核心原则

1. **严禁覆盖或重置 `/opt/airport-ai/repo/.env`**：其中保存了数据库密码与 `DEVICE_CREDENTIAL_ENCRYPTION_KEY`，切勿使用 `--force-env`。
2. **先备份数据库，再升级容器**：`docker-update.sh` 会自动执行 `pg_dump` 备份、代码目录备份与镜像打标，支持一键回滚。

---

## 1. 本机生成预编译包（Windows 开发机执行）

在项目根目录执行以下命令即可生成预编译部署包（包含后端 JAR、仿真器 JAR、前端 `dist/` 与全套部署脚本）：

```powershell
.\scripts\package-docker-prebuilt.ps1
```

生成产物路径：`outputs\airport-ai-docker-prebuilt.tar.gz`

---

## 2. 上传预编译包到服务器 `/tmp/`（Windows 本机执行）

```powershell
scp outputs\airport-ai-docker-prebuilt.tar.gz root@<服务器IP>:/tmp/
```

---

## 3. 在 CentOS 7 服务器执行一键更新

### 首次使用新脚本（需先从压缩包提取更新脚本）

```bash
tar -xzf /tmp/airport-ai-docker-prebuilt.tar.gz -C /tmp scripts/docker-update.sh scripts/docker-start-simulators.sh
sudo bash /tmp/scripts/docker-update.sh --admin-pass <你的admin密码>
```

### 日常免密全自动更新

若已在 `/opt/airport-ai/repo/.env` 中写入 `SIM_ADMIN_PASSWORD=<密码>`（例如 `echo 'SIM_ADMIN_PASSWORD=你的admin密码' >> /opt/airport-ai/repo/.env`），以后每次上传新预编译包后只需执行：

```bash
sudo bash /opt/airport-ai/repo/scripts/docker-update.sh
```

执行后将全自动完成：
**数据库/代码/镜像三重备份 → 保留 `.env` 清理并解压预编译包 → 免 Maven/npm 下载秒级构建重启前后端容器 → 健康检查 → 后端启动自愈托管仿真体令牌同步（缺失或不可解密时自动重签发）→ 脚本批量确认全部活跃仿真体心跳上线**。

> **令牌同步自愈说明**：
> - 后端启动后默认开启托管仿真体启动自愈（`DEVICE_SIMULATOR_AUTO_SYNC_ON_STARTUP=true`），自动跳过有进行中任务、非启用状态或远程仿真体，无需在版本升级后逐台人工点击“访问令牌”或“重试自动接入”。
> - 如需在更新后强制全部空闲托管仿真体轮换新令牌，可在执行拉起脚本时追加 `--reissue-tokens`，或在前端“设备管理”页点击**“一键同步仿真令牌”**。

---

## 4. 更新后核查与回滚命令（备查）

```bash
# 查看容器状态、后端健康与 Flyway 迁移日志
cd /opt/airport-ai/repo
docker compose ps
curl -s http://127.0.0.1:8080/actuator/health
docker compose logs --tail=120 backend | grep -iE "flyway|migrated|started"

# 查看历史备份时间戳
sudo bash /opt/airport-ai/repo/scripts/docker-update.sh --list-backups

# 一键回滚到指定时间戳版本（自动恢复代码、数据库与历史镜像）
sudo bash /opt/airport-ai/repo/scripts/docker-update.sh --rollback <备份时间戳>

# 若未涉及数据库结构变更、仅回滚代码与容器，可加 --skip-db-restore
sudo bash /opt/airport-ai/repo/scripts/docker-update.sh --rollback <备份时间戳> --skip-db-restore

# 仅手动批量拉起容器内所有仿真体
sudo bash /opt/airport-ai/repo/scripts/docker-start-simulators.sh
```
