# 修复与独立复测路线图

2026-11-14。执行基线 V2.4，最近验收产品 V1.200。48 项需求中 43 项已按各自验收版本通过，5 项按 BL-012 暂缓。规则为 276 P / 5 NOT_RUN，步骤为 194 P / 6 NOT_RUN。按全部步骤 P 汇总为 92/95 条用例。每条用例的步骤裁决和附加证据备注见[用例总表](../acceptance/stage3/cases.csv)。冻结主线为 `1f3bc9697859376ae947096fcb46e06db36dca6f`。

## 暂缓清单

| 规则 | 原用例与步骤 | 未执行内容 |
| --- | --- | --- |
| NF006.R01 | TC-088.S1 | 10 用户、20 对象、10 并发任务的业务负载 |
| NF007.R01 | TC-088.S2 | 上述负载下一般页面至少 95% 请求在 1 秒内完成 |
| NF008.R01 | TC-037、TC-047 共享步骤已通过 | 开放式规划单次请求 60 秒超时及随后安全降级的专项断言 |
| NF009.R01 | TC-089.S1、S2 | 20 对象按 15 秒上报，态势和任务详情刷新均不超过 15 秒 |
| NF011.R01 | TC-091.S1、S2 | 连续运行 8 小时并核对三类任务结果和追溯记录 |

在 281 条规则与 200 个原步骤内，全部未执行编号均已列于上表。原待核实的 `AC-020`（`TC-077/078`）、`AC-021`（`TC-080`）、`AC-023`（`TC-082`）已于 2026-11-16 在 `main`（`ecd67fc`）完成补测通过，当前 24 项已有完整复测记录，`AC-025`/`AC-026` 随 BL-012 暂缓，`AC-027` 的重启窗口已通过、8 小时窗口暂缓。详见[补充检查表](../acceptance/stage3/ac.csv)。

最终交付另需将三类核心场景的同版端到端确认归档。现存分项报告分别记录行李、特殊旅客和航变场景；本次盘点没有新增同版联测。

## 需求验收索引

规则数按唯一 ruleId 计算。版本列仅填写可定位到正式报告的产品标签，其他已通过项按规则行引用原测证据。

| 需求 | 名称（矩阵） | 规则 P / 总数 | 当前依据 |
| --- | --- | ---: | --- |
| SRS_F001 | 用户登录与预置角色权限 | 9/9 | [V1.110](../acceptance/stage3/SRS_F001-V1.110-独立复测与验收裁决.md) |
| SRS_F002 | 运行总览 | 8/8 | [V1.112](../acceptance/stage3/SRS_F002-V1.112-独立复测与验收裁决.md) |
| SRS_F002A | 标准演示数据集复位 | 5/5 | [V1.199](../acceptance/stage3/SRS_F002A-V1.199-四条规则独立复测.md) |
| SRS_F003 | 设备档案与连接测试 | 8/8 | [V1.115](../acceptance/stage3/SRS_F003-V1.115-独立复测与验收裁决.md) |
| SRS_F004 | 设备代理生命周期管理 | 8/8 | [V1.116](../acceptance/stage3/SRS_F004-V1.116-独立复测与验收裁决.md) |
| SRS_F005 | 设备状态上报与离线判断 | 8/8 | [V1.117](../acceptance/stage3/SRS_F005-V1.117-独立复测与验收裁决.md) |
| SRS_F006A | 设备类型能力边界管理 | 12/12 | [V1.121](../acceptance/stage3/SRS_F006-V1.121-独立复测与验收裁决.md) |
| SRS_F006 | 设备能力画像管理 | 9/9 | [V1.121](../acceptance/stage3/SRS_F006-V1.121-独立复测与验收裁决.md) |
| SRS_F007 | 统一设备代理消息 | 8/8 | [V1.126](../acceptance/stage3/SRS_F007-V1.126-独立复测与验收裁决.md) |
| SRS_F008 | 基线服务模板定义 | 8/8 | [V1.132](../acceptance/stage3/SRS_F008-V1.132-独立复测与验收裁决.md) |
| SRS_F009 | 基线模板试运行与启用 | 8/8 | [V1.134](../acceptance/stage3/SRS_F009-V1.134-独立复测与验收裁决.md) |
| SRS_F010 | 开放式任务目标提交与理解 | 10/10 | [V1.136](../acceptance/stage3/SRS_F010-V1.136-独立复测与验收裁决.md) |
| SRS_F011 | 规划上下文构建 | 8/8 | [V1.138](../acceptance/stage3/SRS_F011-V1.138-独立复测与验收裁决.md) |
| SRS_F012 | 候选计划生成 | 10/10 | [V1.139](../acceptance/stage3/SRS_F012-V1.139-独立复测与验收裁决.md) |
| SRS_F013 | 计划三类校验 | 9/9 | [V1.149](../acceptance/stage3/SRS_F013-V1.149-独立验收与影响复核.md) |
| SRS_F014 | 监督智能体风险判定 | 10/10 | [V1.151](../acceptance/stage3/SRS_F014-V1.151-独立验收与影响复核.md) |
| SRS_F015 | 高风险基线降级 | 9/9 | [V1.156](../acceptance/stage3/SRS_F015-V1.156-整轮独立验收与裁决.md) |
| SRS_F016 | 步骤设备匹配与任务接受 | 8/8 | [V1.160](../acceptance/stage3/SRS_F016-V1.160-整轮独立验收与裁决.md) |
| SRS_F017 | 业务指令下发与执行反馈 | 10/10 | [V1.162](../acceptance/stage3/SRS_F017-V1.162-整轮独立验收与裁决.md) |
| SRS_F018 | 异常识别与恢复 | 10/10 | [V1.166](../acceptance/stage3/SRS_F018-V1.166-整轮独立验收与裁决.md) |
| SRS_F019 | 局部重新规划 | 9/9 | [V1.170](../acceptance/stage3/SRS_F019-V1.170-整轮独立验收与裁决.md) |
| SRS_F020 | 任务监控与任务详情 | 9/9 | [V1.172](../acceptance/stage3/SRS_F020-V1.172-整轮独立验收与裁决.md) |
| SRS_F021 | 人工终止 | 8/8 | [V1.174](../acceptance/stage3/SRS_F021-V1.174-整轮独立验收与裁决.md) |
| SRS_F022 | 旅客服务任务定义管理 | 8/8 | [V1.179](../acceptance/stage3/SRS_F022-V1.179-整轮独立复测与验收.md) |
| SRS_F023 | 二维态势展示 | 10/10 | [V1.182](../acceptance/stage3/SRS_F023-V1.182-整轮独立复测与验收.md) |
| SRS_F024 | 超规行李处置场景 | 9/9 | [V1.185](../acceptance/stage3/SRS_F024-V1.185-整轮独立复测与验收.md) |
| SRS_F025 | 特殊旅客服务场景 | 9/9 | [V1.186](../acceptance/stage3/SRS_F025-V1.186-整轮独立复测与验收.md) |
| SRS_F026 | 航班变更应对场景 | 10/10 | [V1.187](../acceptance/stage3/SRS_F026-V1.187-整轮独立复测与验收.md) |
| SRS_F027 | 任务过程追溯 | 8/8 | [V1.188](../acceptance/stage3/SRS_F027-V1.188-整轮独立复测与验收.md) |
| SRS_F028 | 操作记录 | 8/8 | [V1.189](../acceptance/stage3/SRS_F028-V1.189-整轮独立复测与验收.md) |
| SRS_NF001 | 安全需求 | 1/1 | [V1.190](../acceptance/stage3/SRS_NF001-V1.190-整轮独立复测与验收.md) |
| SRS_NF002 | 安全需求 | 1/1 | [规则及原测证据](../acceptance/stage3/rules.csv) |
| SRS_NF003 | 安全需求 | 1/1 | [V1.191](../acceptance/stage3/SRS_NF003-V1.191-整轮独立复测与验收.md) |
| SRS_NF004 | 安全需求 | 1/1 | [V1.195](../acceptance/stage3/SRS_NF004-V1.195-整轮独立复测与验收.md) |
| SRS_NF005 | 安全需求 | 1/1 | [V1.197](../acceptance/stage3/SRS_NF005-V1.197-整轮独立复测与验收.md) |
| SRS_NF006 | 性能需求 | 0/1 | BL-012 暂缓 |
| SRS_NF007 | 性能需求 | 0/1 | BL-012 暂缓 |
| SRS_NF008 | 性能需求 | 0/1 | BL-012 暂缓 |
| SRS_NF009 | 性能需求 | 0/1 | BL-012 暂缓 |
| SRS_NF010 | 质量需求 | 1/1 | [V1.192](../acceptance/stage3/SRS_NF010-V1.192-整轮独立复测与验收.md) |
| SRS_NF011 | 质量需求 | 0/1 | BL-012 暂缓 |
| SRS_NF012 | 用户界面需求 | 1/1 | [规则及原测证据](../acceptance/stage3/rules.csv) |
| SRS_NF013 | 兼容性需求 | 1/1 | [规则及原测证据](../acceptance/stage3/rules.csv) |
| SRS_NF014 | 可维护性需求 | 1/1 | [规则及原测证据](../acceptance/stage3/rules.csv) |
| SRS_NF015 | 可靠性需求 | 1/1 | [V1.200](../acceptance/stage3/SRS_NF015-V1.200-独立复测与验收.md) |
| SRS_NF016 | 安全需求 | 1/1 | [V1.196](../acceptance/stage3/SRS_NF016-V1.196-整轮独立复测与验收.md) |
| SRS_NF017 | 可靠性需求 | 1/1 | [规则及原测证据](../acceptance/stage3/rules.csv) |
| SRS_NF018 | 可维护性需求 | 1/1 | [V1.194](../acceptance/stage3/SRS_NF018-V1.194-整轮独立复测与验收.md) |
