# Agent v3运行契约

更新于2026-11-03。本文区分当前运行协议和已验收但未替换的优化候选；配套版本、启动/回退和证据见[项目README](../README.md)。历史候选和失败保留在原验收目录，不作为当前启动说明。

## 配置与入口

Java当前使用分页基线上的联合备选补丁71cc458e479d，Python为agent-candidate-continuation-20261103/candidate/python-94039c9c3799快照，精确路径及运行状态见[项目README](../README.md)。协议为v3，双方AGENT_RUNTIME_BUILD仍为agent-v3-facts-20261031；验收目录名中的v4不是协议版本。

本次修复在共享预算内自动续取小范围明细，逐页核验同一来源、版本、范围和游标；完整统计不因明细分页变成部分统计。模型投影保留原生全部值/引用，复用相同字段和统计，不再重复无待答选择的上轮长回复。模型校验/容量保护时可使用同次读取的完整每日摘要兜底，后续失败不复播旧成功。实际原会话三轮四回合、当前页面USER只读分析及数据审计见[分页修复验收](../.codex/local-acceptance/agent-pagination-20261103/verification.md)。

最新联合备选增量在容量吃紧时先缩无关工具schema，保留真实候选查询，具体课程读取不重复日统计。`find_available_slots`增加 `required_part=daytime` 和 `row_refs`（显式both时两个本轮同源引用）；原生联合options.moves为精确双项目标。`selected_slot.moves`只保留业务描述，选第一项必须重读对应course_id、原位置和版本后两项一起check_change_candidates，再由原动作链登记待确认预览。搜索不生成预览或执行，模型没有confirmed入口；其他课程位置不动的有限搜索不冒充全表腾位。86 Java、218源码/214实际Python及真实浏览器旧会话三轮/新会话3次和实际USER查备选证据见[本轮验收](../.codex/local-acceptance/agent-candidate-continuation-20261103/verification.md)。

## 已验收的优化工具候选（未替换运行服务）

`read_optimization_scope`、`read_schedule_optimization`为只读；`prepare_schedule_optimization`、`revise_schedule_optimization`、`select_schedule_optimization`、`cancel_schedule_optimization`、`prepare_schedule_optimization_undo`属于 `PREPARATION_TOOLS`，仅写准备元数据。Java按当前用户、会话、页面学期及真实任务范围核验；Python强类型白名单拒绝位置、任意权重、actor及confirmed参数。正式确认不提供给模型。

准备立即返回异步任务引用，由原生面板轮询并显示完整差异。`optimization_task`为Java每轮重读的任务描述，解释保留目标，追加要求先读取范围再沿同一preparation/revision修订；旧版本立即失去执行权。未追加时间/软要求时requirements_text为空；有要求时保留用户原文并交Java编译。只有绑定合法完整工作台的优化上下文声明可见未保存修改，普通课表读取的来源语义保留。

候选继续v3/Flash/政策关闭，最终197项Python检查及真实三轮解释后修订、按钮确认和撤销通过；失败历史、源码/证据门槛见[验收记录](../.codex/local-acceptance/schedule-optimization-20261103/verification.md)。此新增范围不代表现有8000已加载新工具，也不构成任意语义或多实例保证。

| 设置 | 当前配套值 |
| --- | --- |
| Java Provider | AGENT_PROVIDER=langchain |
| 双方协议 | AGENT_RUNTIME_PROTOCOL=v3 |
| Python模型 | LLM_PROVIDER=deepseek、DEEPSEEK_MODEL=deepseek-v4-flash |
| 内部凭据 | 双方一致的AGENT_RUNTIME_SERVICE_KEY，由运行入口读取本机私有配置 |
| 模型模式 | thinking和fact review关闭、strict tools开启 |
| 政策检索 | 关闭 |

源码协议缺省值仍为v2，Python的Provider缺省也不代表当前运行配置；不能直接用缺省配置或历史启动脚本代替当前入口。统一Flash，没有新增Pro或双模型对照授权。

当前链路为Java登录门面 → Python /internal/agent/v3/invoke → Java /api/agent/runtime/tools/{tool}。tool_context_ref仅用于传输，不进模型、历史或用户回复；内部鉴权限显式标记handler。v3模式不挂载旧/invoke和/tools/*。

## 工具、事实与来源

工具包括resolve_entities、list_timetable_sources、read_timetable、analyze_timetable、compare_timetables、read_rules_and_exclusions、read_task_progress、read_change_history；读取真实课节后按能力开放find_available_slots及check_change_candidates。Python不执行业务写入。

已保存课表、已保存草稿1–3及最新已发布求解方案可读取，目录本身不是课表内容。最新方案绑定plan版本及原求解规则，不能默认为saved或直接作为写入目标，须先保存或另存草稿。工作台未保存拖拽不可见。

实体按实际学期核验，未知或重名先澄清，不猜ID或回退全表。来源摘要绑定规则、范围及原生记录，变更使旧行/证据/候选失效。每页最多12条明细，全量统计由Java快照计算，不能以分页数量补称周合计。

备选为有限搜索，空结果不证明全局无解。required_part指定的上午/下午/晚间为整课块硬筛选；星期、起始节次及避开周五下午等按工具契约排序，不能一概解释为硬筛选。

普通交流用submit_dialogue；工具尝试后用submit_result，不用对话掩盖失败。Flash组织业务回复和下一步，Java提供原生短事实并核验引用、来源、显式数字和动作状态；完整原生回执折叠。最新取证失败不得重放旧成功备选，过滤不是任意自然语义的全证明。

## 同会话记忆

Java会话事务保存conversation_memory版本1，active_task独立于last_query，包含原始请求、有效goal、scope、已核实类型、原生时间偏好及修订、阶段和待答问题；每轮给Flash精简task_memory。

解释、临时查询或临时未知身份问题保留任务；同scope新原生动作推进任务，切新对象不继承旧类型/时间。取消查询清活动任务，账号和session隔离；没有跨会话长期偏好或聊天归档。

类型与精确备选映射绑定用户实际选择、原任务、版本及目标。新轮重读完整合班并重验目标和业务版本，不恢复旧source_ref、row_ref、candidate_ref或执行权。历史截短及服务类实例重建有定向覆盖，不代表所有故障恢复都已验证。

## 预览与确认

模型只提交本轮Java候选引用。保存课表行ID不是Lesson ID，须按课程、班级、原时段和长度唯一映射；不完整合班、不同步及仅手工记录明确拒绝。多课候选按最终状态复用原生约束，保持原连续节数。

Java最终短事务重验页面写入学期、源/规则版本及候选后创建10分钟预览，与回复及会话共同提交；模型调用在写事务外。确认只提交服务端actionId、sessionId及semesterCode，Java核真实ADMIN、归属、有效期、运行状态及快照后执行并保存幂等结果。

解释或失败保持已有预览，目标/限制变更才替换；新分析期间前端暂停确认。当前构建拒绝其他构建的待执行预览，已执行动作仍可查结果。已保存课表沿用审计及撤销；草稿沿用自身版本和不支持撤销的既有边界。

GET /api/agent/actions/{actionId}?sessionId=...&semesterCode=...查询实际状态；网络丢失先查结果，不自动重写。POST /api/agent/actions/confirm及/cancel与会话最终事务配合，不回调聊天或重新解析自然语言。

## 请求控制与预算

requestId为标准小写UUID。同用户、UUID、会话和内容的已完成请求返回原结果；运行中或无可恢复结果返回4093，不同内容重用编号返回4002。回执为单实例内存，5分钟、最多256条；重启或过期后的未知状态不能当完成，也不是永久幂等或跨实例恢复。

GET /api/agent/requests/{requestId}?sessionId=...查询回执；POST同路径/cancel，正文为sessionId。停止通过版本与租约围栏竞争，完成先提交则返回真实结果；停止不撤销已提交业务，不保证供应商立即停止计算或计费。重置会话失效其旧回执。

单轮90秒，模型最多6次、工具最多8次；模型单次最多30秒、工具单次最多8秒，收尾预留12秒。失败读取及模型瞬时失败最多各重试一次并计入预算，工具顺序执行。输入容量估算上限16k，不是精确计费token；缺用量不推算账单。

模型工具消息通过无损投影压缩：同构记录可用columns/rows表示，重复定义可引用同轮payload_id；原API、Java事实和数值保持，payload_id不构成来源或授权。当前工具消息不因旧历史压缩被移除。

前端聊天超时110秒，保留外部取消信号；刷新查原回执，不重发问题。Markdown渲染转义原始HTML、限制链接协议并移除Markdown图片。

## 验收范围

最新记忆增量有91项Java、17项Python及隔离三轮“解释→改下午→第一个”通过；隔离链路到待确认预览，核SQL目标、刷新、清理及源29张业务表不变。实际上线仅“任务→解释→改下午”三轮只读、刷新及29张业务表不变，无预览或执行。

预览曾用满6次模型调用，仍有补读/纠错及表达冗余。没有新增当前增量的确认执行/撤销、“一起”联合任务、旧全集或并发专项证据。原始失败和独立评审见[最新验收说明](../.codex/local-acceptance/agent-v4-conversation-memory-20261102/verification.md)，本次文档修改不增加测试结论。
