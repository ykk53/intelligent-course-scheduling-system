# 智能排课系统后端

更新于2026-11-03。当前运行配套、恢复入口及验收边界见[项目README](../README.md)。本地8080使用不可变JAR，Python8000使用配套快照，开发构建不会自动更新服务。

## 当前课表智能优化候选

新增 `modules/schedule/optimization` 与 `/api/schedule/optimizations`，共用BALANCE/INSERT准备、异步搜索、revision及完整原生校验。`prepare`、`{id}/revise`、`select`、`cancel`、`undo`只写准备元数据；正式执行复用 `/api/agent/actions/confirm`，核验revision、候选哈希、当前完整工作台及数据库输入。`current`/`{id}`恢复状态，`tasks/{taskId}/report`读取独立审计；旧任务清理不恢复执行权。

缺省 `schedule.optimization.enabled=false`。新表及禁用后的来源写入guard见[迁移说明](../database/schedule_optimization_migration.md)。本地验收及不可变候选已通过，但尚未部署。当前8080为分页基线上的联合备选修复71cc458e479d，未执行优化迁移；后续完整配套须合入最新读取及续接修复并补验。

当前 `find_available_slots`支持保存课表单课查询及显式理论/实验both的双引用联合查询，白天按完整规则时段硬筛选。其他课保持位置，保守避开班级/教师已有占用，候选同时经原生批量检查；选项持久描述重读核验后才能进入双项未执行预览。它不启动整表求解，也不自动确认动作。

## 技术栈

Java编译目标17、Spring Boot 3.3.4、Spring Data JPA、MySQL 8、Timefold Solver 1.14.0。JWT由自定义拦截器校验，密码编码使用BCrypt；依赖以[pom.xml](pom.xml)为准。

## 数据库与开发构建

新建数据库请按[本地运行指南](../README.md#本地运行)执行初始化脚本和模拟数据脚本。Hibernate 使用 `ddl-auto: none`。

在本目录执行开发构建：

```powershell
mvn -q clean compile
mvn -q test
mvn -q clean package -DskipTests
```

打包跳过测试不代表测试通过。按改动范围选取测试，数据库/浏览器/模型验收使用隔离副本并显式启用。仅修改Markdown时核对路径和命令，无需运行Maven。

运行配置由环境变量提供，见[配置模板](../.env.example)。录制验收和原表回归在显式指定外部测试资料时启用。

## 主要接口

| 领域 | 入口与说明 |
| --- | --- |
| 健康 | GET /api/health |
| 认证 | POST /api/auth/login、GET /api/auth/me、POST /api/auth/logout |
| 课程 | /api/courses分页/创建，/{id}详情/更新/删除，/import教学任务导入 |
| 工作台 | /api/schedules读取，/run求解，/save保存，/tasks/{taskId}进度 |
| 原生求解与校验 | /api/schedule/*，与工作台接口并存 |
| 设置与学期 | /api/system/settings、/api/semesters |
| 教师偏好 | GET /api/teachers?semester=...；GET /api/teachers/preference?semester=...&teacherId=...；POST /api/teachers/preference按semester/teacherId/version/slots保存，仅ADMIN |
| 草稿、参与及绑定 | 见schedule模块的Draft、Exclusion和TheoryLabBinding Controller |
| 历史课表 | /api/reports/history/import、/classes、/classes/latest、/timetable、/search |
| 助手 | /api/agent/providers、/chat、/conversation/reset、/actions/confirm、/actions/cancel |
| 助手恢复与诊断 | /api/agent/actions/{actionId}、/requests/{requestId}及其/cancel、/traces/{traceId} |
| 内部工具 | /api/agent/runtime/tools/{tool}，专用服务鉴权与本轮上下文 |

此表为导航，不是完整参数或权限清单，HTTP方法、DTO和角色注解以Controller为准。响应为`{ code, message, data }`，业务成功看`code=0`，不能只看HTTP状态。

健康与登录公开；普通业务使用Bearer JWT，内部工具使用专用服务凭据。固定管理员兼容登录、用户管理角色限制、退出不使旧JWT失效等欠账仍存在，用户已决定按当前单用户、低敏感场景暂缓处理。本次只同步文档，不改变认证逻辑。

## 当前Agent与求解器

已验收配套入口显式设置`AGENT_PROVIDER=langchain`、`AGENT_RUNTIME_PROTOCOL=v3`、双方一致的`AGENT_RUNTIME_BUILD=agent-v3-facts-20261031`及服务密钥；Python使用`deepseek-v4-flash`。政策检索、thinking和首稿复核关闭，strict tools开启。源码仍保留v2缺省及其他兼容Provider，不能据此推断当前运行配置。

详见[v3运行契约](../langchain_service/RUNTIME_V3.md)。评分版本为9、theory-first-v1，使用1硬11软分层评分；约束及优先级以TimetableConstraintProvider、TimetableScorePolicy和实际规则快照为准，不沿用早期“15条约束、5硬10软”的说明。
