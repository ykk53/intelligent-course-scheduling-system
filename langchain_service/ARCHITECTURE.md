# 排课Agent运行结构

更新于2026-11-02。当前本地运行v3，Java使用最新已验收不可变JAR（当前版本见[项目README](../README.md)），Python使用conversation-memory配套快照，统一deepseek-v4-flash，政策检索关闭。后续Java业务增量不代表Agent协议升级或新增模型验收，协议细节见[RUNTIME_V3.md](RUNTIME_V3.md)。

## 当前主流程

1. 前端调用Java /api/agent/chat。Java绑定真实用户、会话、页面学期、查询范围和请求租约，提供持久任务记忆及允许能力。
2. Java调用Python /internal/agent/v3/invoke。Python通过LangChain bind_tools向Flash暴露本轮允许的原生读取、候选核验和提交工具。
3. Python回调Java /api/agent/runtime/tools/{tool}。Java核验专用服务凭据、本轮上下文、租约、实体和版本，生成事实、来源、行及候选引用。
4. 普通对话用submit_dialogue，工具尝试后用submit_result。Flash组织受证据约束的业务衔接和下一步，Java核验事实、引用和动作状态，原生详情单独折叠。
5. 模型只提交本轮Java候选引用。Java最终短事务重验后创建待确认预览，与会话及回复共同提交。用户按钮确认后Java独立核验真实ADMIN、归属、学期、有效期及快照，再执行业务操作。

外部模型调用不持有业务写事务；Python不执行调课、确认、撤销或求解写入。旧预览、旧引用和任务描述不构成本轮执行权限。

## 主要模块

| 层 | 模块 | 责任 |
| --- | --- | --- |
| Python入口 | routers/runtime_v3_router.py | 内部协议及服务鉴权 |
| Python编排 | agent_runtime/v3_runtime.py | 工具循环、预算、提交及失败处理 |
| Python协议 | agent_runtime/v3_models.py | v3请求、状态补丁和提交 |
| Python上下文/回复 | agent_runtime/conversation_context.py、grounded_reply.py | 记忆适用核验、事实回复修复与保底 |
| Java事实 | AgentReadOnlyRuntimeService、AgentRuntimeContexts、AgentReadTools、AgentReplyFacts、AgentBusinessNarrative | 可信范围、证据及最终回复 |
| Java候选/执行 | AgentChangeCandidateService、AgentActionService | 候选、预览、确认、幂等及业务事务 |
| Java记忆 | AgentConversationContext及会话持久层 | 活动任务、最近查询、类型及精确备选 |
| Java请求控制 | AgentRunRegistry | 单实例短期回执、去重及停止围栏 |

## 记忆与来源

agent_conversation保存同账号同session的状态及最近40条消息；conversation_memory版本1将active_task与last_query分开。活动任务记录原始请求、最新有效goal、范围、类型、时间偏好修订、阶段及待答问题，普通解释或临时查询不覆盖活动任务。

下一轮恢复任务描述后仍须重读课表和核验来源。精确备选绑定原任务、源版本、原时段、连续节数及目标，不能把重搜的新第一项冒充旧备选一。历史淘汰及服务类实例重建有定向覆盖，不等于跨会话长期偏好。

来源为已保存课表、已保存草稿和最新已发布求解方案；工作台未保存修改不可见。分页明细不能冒充全量统计，分析不能证明候选可执行；来源或规则变化使相关证据失效。

## v2兼容路径

源码缺省协议仍为v2，当前配套入口显式启用v3。v2使用/invoke、understanding.py、state_machine.py、dispatch.py及旧backend_client.py，Dify适配保留兼容。Python在v3模式不挂载旧/invoke和/tools/*，不能用旧路径检查当前服务。

v3使用专用服务凭据及本轮工具上下文，不借管理员账号读取业务。旧工具文件、默认配置或Dify工作流的存在不代表当前运行经过该路径；v2测试不能充当v3验收。

## 验证和边界

最新增量覆盖同会话续接、解释、时间改口及精确备选预览，原始成功/失败记录见[最新验收说明](../.codex/local-acceptance/agent-v4-conversation-memory-20261102/verification.md)。实际部署检查仅三轮只读对话、刷新和29张业务表不变，没有新增确认执行、联合任务、并发或稳定性专项结论。

最新预览曾用满6次模型调用，仍需补读、参数纠错，表达有冗余；过滤不能证明任意自然语义都正确。请求回执在单实例内存，与数据库会话记忆不同，重启不保证恢复短期回执。评测入口见[agent_eval说明](../agent_eval/README.md)。
