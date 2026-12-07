# 智慧机场人工智能集群协同服务平台

当前发布版本：**`v1.6.0`（V1.6）**（产品改进汇总见 [产品改进汇总](docs/产品改进汇总.md)，需求基线与复测总览见 [修复与独立复测路线图](docs/ROADMAP.md)）。

---

## 一、项目结构

```text
backend/            Spring Boot 3.2.5 单体应用（Java 17 + MyBatis + Flyway V1~V52）
simulator/          独立设备仿真运行时（四类设备驱动 + SimulatorFastMain 极速启动）
frontend/           Vue 3 + Vite + Ant Design Vue + Leaflet/Geoman 管理后台
docker/             Docker 构建文件（含免依赖编译的 Dockerfile.prebuilt 与 Nginx 配置）
scripts/            本机一键启动、Docker 部署/更新、预编译打包与公司 SVN 同步脚本
docs/               部署更新文档、复测修复汇总与产品改进汇总
docker-compose.yml  PostgreSQL 15 + Redis 7.2 + 后端 + 前端容器编排
```

---

## 二、核心功能与当前版本特性（`v1.6.0`）

- **认证与权限治理**：预置系统管理员 / 配置管理员 / 运行操作员三角色、密码锁定/解锁、Redis 30 分钟空闲会话失效、跨角色操作审计日志。
- **设备接入与仿真托管**：支持真实设备与本机托管仿真体（支持四类设备：`SMART_DISPLAY`、`BAGGAGE_SCANNER`、`FLIGHT_DELAY_BOARD`、`MOBILE_ROBOT`），自动签发独立 Bearer 令牌（SHA-256 摘要 + AES-GCM 密文）与自动端口分配（`18100～18199`），系统接入总量上限可配置为 **30 台**。
- **航站楼矢量地图与空间规则**：`2000×600` 矢量地图（18 条区域走廊 + 68 个带互不重叠矩形边界的品牌化 POI 点位），支持 Leaflet-Geoman 在线编辑与 GeoJSON 导入导出，强制跨隔离区与服务距离校验（固定设备 `650` / 移动机器人 `1600`）。
- **智能规划与监督降级**：支持任意多个规划模型独立配置（自定义模型名、HTTPS 地址、独立加密 API Key、启停与顺位调整），按顺位自动故障切换（默认千问 API 顺位：`MiniMax/MiniMax-M4` → `qwen4-max` → `kimi-k3.1-pro` → `deepseek-v4.1-flash` → `gpt-6.1-sol`，`CONFIG_ADMIN` 维护、`SYSTEM_ADMIN`/`OPERATOR` 只读查看与审计查询），具备三类硬校验、监督风险判定、基线降级、局部重规划与“接驳 → 陪同 → 自动归位”闭环。
- **四大服务场景与协同看板**：覆盖超规行李处置、特殊旅客服务、航班变更应对及通用协同服务（`GENERAL_SERVICE`），提供协同任务看板实时/回放动画、全链路中文事件追溯及 `V1.5-DEMO-20261126` 标准演示数据原子复位。

---

## 三、快速启动与部署

### 1. Windows 本机一键启动（开发与演示）
确保本机已启动 PostgreSQL 15 与 Redis，并在根目录备好 `user.md`（仅本地使用，已忽略不入库）：
```powershell
# 一键并行启动后端 (:8080)、全部活跃仿真体与前端 (:5173)
.\scripts\start-all.cmd
```
常用管理命令：
```powershell
.\scripts\manage-local-test.ps1 -Action Status
.\scripts\manage-local-test.ps1 -Action Stop
```

### 2. CentOS 7 Docker 容器化部署与预编译更新
- **首次部署**：参见 [CentOS 7 测试环境 Docker 部署文档](docs/CentOS7测试环境Docker部署文档.md)。
- **日常免依赖预编译更新**（详见 [CentOS 7 预编译包一键更新指南](docs/CentOS7预编译包一键更新指南.md)）：
  ```powershell
  # 1) 本机打包
  .\scripts\package-docker-prebuilt.ps1
  # 2) 上传至服务器 /tmp/ 后执行一键更新
  scp outputs\airport-ai-docker-prebuilt.tar.gz root@<服务器IP>:/tmp/
  ```
  ```bash
  sudo bash /opt/airport-ai/repo/scripts/docker-update.sh --src /tmp/airport-ai-docker-prebuilt.tar.gz
  ```

### 3. 版本发布与三向同步（Git 远端 ↔ CentOS 7 ↔ 公司 SVN）
- 规范流程与 AI Agent 启动提示词见 [版本发布与三向同步操作指南](docs/版本发布与三向同步操作指南.md)。
- 一键导出纯净程序代码（`backend/`、`frontend/`、`simulator/`）同步至独立公司 SVN 工作区：
  ```powershell
  .\scripts\sync-to-svn.ps1 -SvnDir "C:\svn\airport-ai" -GitRef "v1.5.1" -AutoCommit
  ```

---

## 四、核心文档导航

- **部署与发布**：
  - [CentOS 7 测试环境 Docker 部署文档](docs/CentOS7测试环境Docker部署文档.md)
  - [CentOS 7 预编译包一键更新指南](docs/CentOS7预编译包一键更新指南.md)
  - [版本发布与三向同步操作指南](docs/版本发布与三向同步操作指南.md)
- **产品改进与复测汇总**：
  - [产品改进汇总（PI-001 ～ PI-008）](docs/产品改进汇总.md)
  - [修复与独立复测路线图](docs/ROADMAP.md) · [基线变更记录](docs/BASELINE_CHANGES.md)
