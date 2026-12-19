# RepairCrew · 多 Agent 协同报修 — 需求与测试手册

> 项目：C:\Users\a1554\Mendix\Agents（Studio Pro 11.12.9，本地运行 http://localhost:8082）
> 模型：本地 Ollama `qwen2.5:7b`（OpenAI 兼容接口 http://localhost:11434/v1）
> 构建方式：Studio Pro 内 Maia 4 轮建模 + 1 轮修复；安全设置手工完成
> 日期：2026-12-17

---

## 1. 选题理由

| 诉求 | 本案例如何满足 |
|---|---|
| 容易理解 | 工厂报修是人人见过的场景：先判断是什么故障 → 再分析原因 → 最后写给领导看的简报，正好对应三个角色 |
| 可观察 | 每点一次「运行下一步」只推进一个 Agent；详情页三栏并排显示三位 Agent 的产出，下方运行记录逐条留痕（谁、何时、输出、成败） |
| 体现“协同” | 后一个 Agent 的提示词里直接引用前一个的输出（`{{TriageResult}}`、`{{DiagnosisResult}}`），通过 Context entity 自动“交接”，不需要写任何拼接代码 |
| 规模可控 | 1 个枚举、2 个实体、1 个关联、4 个微流、4 个页面、2 个菜单 |

## 2. 需求规格（六段式）

**背景**：车间报修单靠人工分诊、找工程师诊断、再写简报，周期长且质量不一。
**目标**：用三个分工明确的 AI Agent 串成流水线，自动完成分诊 → 诊断 → 简报，过程全程留痕。
**约束**：使用本地模型（无法访问 Anthropic / Azure）；Agent 用 Agent Commons 的 Single Call（Task）类型；微流里通过 `Call Agent Without History` 调用；不改动现有模块。
**详细规则**：见 BR 表。
**验收**：第 6 节全部用例通过；Studio Pro Errors = 0。
**输出**：模块 RepairCrew、3 个运行期 Agent、本手册。

### 2.1 三个 Agent

| Agent（Title） | 角色 | 读入变量 | 产出写入 |
|---|---|---|---|
| RC_Triage | ① 分诊员 | EquipmentName, Description | TriageResult |
| RC_Diagnosis | ② 诊断工程师 | EquipmentName, Description, **TriageResult** | DiagnosisResult |
| RC_Report | ③ 报告审核员 | EquipmentName, Description, **TriageResult, DiagnosisResult** | ReportResult |

三者均为：Usage type = Task（Single Call），Model = Qwen2.5 7B (Ollama)，Context entity = `RepairCrew.RepairRequest`，版本 v1 设为 In use。提示词全文见附录 A。

### 2.2 业务规则（BR）

| 编号 | 规则 | 确切提示 / 结果 |
|---|---|---|
| BR-01 | 设备名称为空不能保存 | 警告「请填写设备名称」，不提交 |
| BR-02 | 故障描述去空格后少于 10 字不能保存 | 警告「故障描述至少10个字」，不提交 |
| BR-03 | 报修单号为空时自动编号 | `RR-yyyyMMddHHmmss` |
| BR-04 | 「运行下一步」按状态推进：新建 → 已分诊 → 已诊断 → 已完成，每次只调用一个 Agent | 状态和对应结果字段更新 |
| BR-05 | 每步成功 | 信息「第N步 <步骤> 已完成」，写成功运行记录 |
| BR-06 | 每步失败（找不到 Agent / 调用无响应） | 警告「第N步 <步骤> 失败，详见运行记录」，写失败运行记录，**状态不变**，可重试 |
| BR-07 | 已完成后再运行 | 信息「该报修单三步已全部完成」，不调用 Agent、不写记录 |
| BR-08 | 后一步 Agent 必须基于前一步结果 | 通过提示词变量 `{{TriageResult}}` / `{{DiagnosisResult}}` 传递 |
| BR-09 | 有运行记录的报修单不能删除 | 「该报修单已有 Agent 运行记录，不能删除」 |
| BR-10 | 演示数据幂等 | 首次「已创建 3 条演示报修单」；再次「演示数据已存在，未重复创建」 |
| BR-11 | 运行记录只读，时间显示 `yyyy-MM-dd HH:mm:ss` | 无新建 / 编辑 / 删除按钮 |

## 3. 模型清单（模块 RepairCrew）

**枚举** `ENUM_RepairStatus`：NewRequest(新建)、Triaged(已分诊)、Diagnosed(已诊断)、Reported(已完成)
（`New` 是保留字，Maia 自动改为 `NewRequest`。）

**实体**
- `RepairRequest`：RequestNo(20)、EquipmentName(100)、Description、TriageResult、DiagnosisResult、ReportResult（无限长）、Status（默认 NewRequest）
- `AgentRunLog`：StepNo、StepName(50)、AgentTitle(100)、Output、RunAt、IsSuccess（默认 false）
- 关联 `AgentRunLog_RepairRequest`（多对一，删除父对象时若有子对象则禁止）

**微流**（Microflows 文件夹）

| 微流 | 作用 |
|---|---|
| ACT_RepairRequest_Save | 校验 BR-01/02，自动编号 BR-03，提交并关闭 |
| SUB_RepairRequest_CallAgent | 按 Title 检索 `AgentCommons.Agent` → `Call Agent Without History`（Context = 当前报修单）→ `GenAICommons.Response_GetModelResponseString` → 写 AgentRunLog → 返回文本（失败返回 empty） |
| ACT_RepairRequest_RunNextStep | 按状态分支调用上一个子微流，写回结果和状态（BR-04~07） |
| ACT_RepairCrew_SeedData | 3 条演示报修单（BR-10） |

**页面**：RepairRequest_Overview（列表 + 新建 / 打开流水线 / 初始化演示数据 / 编辑 / 删除）、RepairRequest_NewEdit（弹窗）、RepairRequest_Pipeline（三栏结果 + 运行记录）、AgentRunLog_Overview（只读）
**导航**：Responsive 菜单最前新增「Agent 运行记录」「报修单」

**安全（手工）**：模块角色 RepairCrew.User；两实体 User 可增删、全部属性读写；3 个 ACT 微流和 4 个页面授权给 User；项目用户角色 Administrator、User 映射到 RepairCrew.User。

## 4. 过程记录

| 轮次 | 内容 | 结果 |
|---|---|---|
| 准备 | 在应用中新建 OpenAI 连接 `Ollama Local` → `http://localhost:11434/v1`，模型 `qwen2.5:7b` | My Support Agent 测试通过 |
| P1 | 领域模型 + 删除行为 | 成功；Maia 无法改模块安全，改为手工配置 |
| P2 | 4 个微流 | 一次成功，0 错误 |
| P3 | NewEdit 弹窗 + Pipeline 页 | 成功；出现 2 个 CE0106（微流未授权角色）→ 手工授权 |
| P4 | Pipeline 改只读与中文标签 + 两个 Overview + 导航 | 成功；3 个 CE0557（页面未授权）→ 手工授权，Errors = 0 |
| 运行期 | 在 Agents 页面建 RC_Triage / RC_Diagnosis / RC_Report 并设 In use | 完成 |
| UAT | 跑用例，发现 D-02 | 1 轮 Maia 修复，回归通过 |

## 5. 缺陷表

| 编号 | 现象 | 原因 | 修复 | 回归 |
|---|---|---|---|---|
| D-02 | 运行时间显示为 `12/17/2026, 9:57 AM`，没有按 `yyyy-MM-dd HH:mm:ss` | Data grid 2 的 DateTime 列使用了默认的区域格式 | 两个页面的 RunAt 列改为动态文本 `formatDateTime($currentObject/RunAt,'yyyy-MM-dd HH:mm:ss')` | 通过（两页均显示 `2026-12-17 10:00:40` 格式，倒序不变） |
| 安全-1 | Maia 不能新建模块角色或修改访问规则 | Maia 能力限制 | 手工在 Module / App Security 中配置 | 通过 |

## 6. 测试用例与结果

**环境**：Ollama 运行中且已拉取 `qwen2.5:7b`；应用在 Studio Pro 中运行；以管理员登录；3 个 Agent 已设为 In use。

### A 页面与初始化
| ID | 步骤 | 预期 | 规则 | 结果 |
|---|---|---|---|---|
| A1 | 点菜单「报修单」 | 列表为空，含 新建 / 打开流水线 / 初始化演示数据 按钮 | — | 通过 |
| A2 | 点「初始化演示数据」 | 提示「已创建 3 条演示报修单」，列表马上出现 3 条，状态「新建」 | BR-10 | 通过 |
| A3 | 再点一次 | 提示「演示数据已存在，未重复创建」，仍是 3 条 | BR-10 | 通过 |

### B 新建与校验
| ID | 步骤 | 预期 | 规则 | 结果 |
|---|---|---|---|---|
| B1 | 新建 → 不填直接保存 | 「请填写设备名称」，弹窗不关 | BR-01 | 通过 |
| B2 | 设备填「冲压机 P-5」，描述「有异响」→ 保存 | 「故障描述至少10个字」 | BR-02 | 通过 |
| B3 | 描述补足到 10 字以上 → 保存 | 弹窗关闭，列表出现 `RR-20261217095722`，状态「新建」 | BR-03 | 通过 |
| B4 | 操作列铅笔 → 改设备名 → 保存 | 列表更新，单号不变 | BR-03 | 待执行 |

### C 流水线（正向，RR-DEMO-01 注塑机 3号）
| ID | 步骤 | 预期 | 规则 | 结果 |
|---|---|---|---|---|
| C1 | 选中行 → 打开流水线 → 运行下一步 | 「第1步 分诊 已完成」；状态「已分诊」；① 栏出现三行结论；记录 1 条 Yes | BR-04/05 | 通过（类别：液压 / 紧急程度：高） |
| C2 | 再点运行下一步 | 「第2步 诊断 已完成」；② 栏给出原因、步骤、备件，**且以液压为主线** | BR-04/05/08 | 通过（液压油泵磨损 / 冷却故障 / 系统进气） |
| C3 | 再点运行下一步 | 「第3步 报告 已完成」；状态「已完成」；③ 栏引用分诊与诊断，最后一行为结论 | BR-04/05/08 | 通过（结论：需外协） |
| C4 | 已完成后再点 | 「该报修单三步已全部完成」；运行记录仍为 3 条 | BR-07 | 通过 |

### D 失败与重试（RR-DEMO-02 贴片机 SMT-2）
| ID | 步骤 | 预期 | 规则 | 结果 |
|---|---|---|---|---|
| D1 | 完成第 1 步后，把 Agent `RC_Diagnosis` 临时改名为 `RC_Diagnosis_OFF`，运行下一步 | 警告「第2步 诊断 失败，详见运行记录」；新增记录 No /「未找到 Agent：RC_Diagnosis」；状态仍「已分诊」 | BR-06 | 通过 |
| D2 | 把名字改回 → 再运行下一步 | 「第2步 诊断 已完成」；状态「已诊断」；失败记录保留 | BR-06 | 通过 |
| D3 | 运行第 3 步 | 「第3步 报告 已完成」 | BR-04 | 通过 |
| D4 | 停掉 Ollama 后运行下一步 | 警告失败；记录「Agent 调用失败，请检查模型连接」 | BR-06 | 待执行 |

### F 数据完整性
| ID | 步骤 | 预期 | 规则 | 结果 |
|---|---|---|---|---|
| F1 | 删除 RR-DEMO-01（有运行记录）并确认 | 报错「该报修单已有 Agent 运行记录，不能删除」，记录仍在 | BR-09 | 通过 |
| F2 | 删除没有运行记录的单（如 RR-2026…） | 删除成功 | BR-09 | 待执行 |
| F3 | 菜单「Agent 运行记录」 | 无新建 / 编辑 / 删除；显示报修单号；按时间倒序 | BR-11 | 通过 |
| F4 | Agent 列过滤输入 `Triage` | 只剩 2 条 RC_Triage 记录 | BR-11 | 通过 |
| F5 | 查看运行时间列 | `yyyy-MM-dd HH:mm:ss` | BR-11 | 修复 D-02 后通过 |

### G 门禁
| ID | 检查 | 结果 |
|---|---|---|
| G1 | Studio Pro Errors pane | 0 错误（仅 1 条预先存在的 CW0700 弃用提示） |

### 汇总
共 21 条：**通过 18，待执行 3**（B4、D4、F2），失败 0。修复缺陷 1 个（D-02）。

## 7. 已知限制

1. **7B 小模型的质量有限**：两张单的结论都是「需外协」，简报更像在复述字段，不太像精炼的总结。换更大的模型（如 qwen3:8b / 14b）或在 RC_Report 的提示词里加示例可以改善。
2. **同步调用**：每一步要等模型返回（本地约 5~15 秒），期间页面没有进度提示。
3. **按 Title 找 Agent**：Agent 改名会导致找不到（D1 就是用这一点造的失败）。正式使用时可以改成常量或 UUID。
4. **User 角色没有 AgentCommons 权限**：微流默认不做实体访问检查，所以现在能用；如果把 SUB 微流改成 Apply entity access，就需要补授权。
5. 菜单顺序是「Agent 运行记录」在前、「报修单」在后，与原设想相反，不影响功能。

## 8. 下一批 Story 建议

- 「一键运行全部」按钮（循环调用直到已完成或失败）
- 加一个「质检员」Agent：如果 ③ 的结论与 ① 的紧急程度矛盾，就打回 ② 重新诊断（体现 Agent 之间的反馈回路）
- 给 RC_Diagnosis 加 Tool：查询同类设备的历史报修单，作为诊断依据
- 运行记录增加耗时（毫秒）和 Token 用量列

---

## 附录 A · Agent 提示词全文

**RC_Triage**
- System：你是工厂设备维修的分诊员。根据设备名称和故障描述，判断故障类别和紧急程度。只输出三行，不要输出其他内容：
  类别：电气/机械/液压/气动/软件/其他（选一个）
  紧急程度：高/中/低（选一个）
  理由：一句话
- User：`设备：{{EquipmentName}}` / `故障描述：{{Description}}`

**RC_Diagnosis**
- System：你是资深设备维修工程师。根据故障描述和分诊员给出的分诊结论，给出诊断。用中文，按以下格式输出，总长度不超过200字：
  可能原因：最多3条，按可能性从高到低
  排查步骤：最多5步
  所需备件：列出名称，没有则写"无"
- User：`设备：{{EquipmentName}}` / `故障描述：{{Description}}` / `分诊结论：{{TriageResult}}`

**RC_Report**
- System：你是维修报告审核员，负责给车间主任写简报。综合故障描述、分诊结论和诊断意见，写一段不超过120字的中文简报，最后单独一行写「结论：可自行处理」「结论：需外协」或「结论：需停机」三者之一。如果诊断意见与分诊结论矛盾，在简报中指出。
- User：`设备：{{EquipmentName}}` / `故障描述：{{Description}}` / `分诊结论：{{TriageResult}}` / `诊断意见：{{DiagnosisResult}}`

## 附录 B · Maia 提示词（可复用）

- **P1**：创建模块 RepairCrew：枚举 ENUM_RepairStatus …；实体 RepairRequest …；实体 AgentRunLog …；关联 AgentRunLog_RepairRequest，删除 RepairRequest 时若存在关联 AgentRunLog 则禁止删除，提示「该报修单已有 Agent 运行记录，不能删除」。只做领域模型和安全。完成后检查一致性错误。
- **P2**：在 RepairCrew 新建文件夹 Microflows，创建 ① ACT_RepairRequest_Save ② SUB_RepairRequest_CallAgent（检索 AgentCommons.Agent → Java action AgentCommons.Agent_Call_WithoutHistory，OptionalContextObject = $RepairRequest → GenAICommons.Response_GetModelResponseString → 写日志）③ ACT_RepairRequest_RunNextStep（按状态分支）④ ACT_RepairCrew_SeedData …
- **P3**：RepairRequest_NewEdit（PopupLayout）+ RepairRequest_Pipeline（三栏 layout grid + 运行记录 Data grid 2）
- **P4**：Pipeline 字段改只读与中文标签；RepairRequest_Overview、AgentRunLog_Overview（只读）；导航新增两项
- **修复**：「修复 D-02，其他不变：… RunAt 列改为 Dynamic text，内容为 formatDateTime($currentObject/RunAt, 'yyyy-MM-dd HH:mm:ss') …」

> 经验：Maia 目前**不能**改模块安全（模块角色、访问规则、微流/页面授权），每次建完要预留手工步骤；建议今后在 P1 后就把角色建好，P3/P4 完成后立刻补页面和微流授权。
