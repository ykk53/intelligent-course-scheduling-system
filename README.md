# 智能排课系统

基于 Vue、Spring Boot 和 Timefold 的排课应用，支持导入教学任务、编辑课表、运行约束求解和查看导出结果。LangChain 助手可按需启用。

## 目录

- [后端](backend/) 提供登录、数据导入、课表和求解 API
- [前端](frontend/) 提供排课工作台
- [LangChain 服务](langchain_service/) 提供可选的智能助手
- [数据库](database/) 提供 MySQL 建库脚本和模拟数据
- [模拟教学任务](examples/demo-course-tasks.xlsx) 和 [模拟公共课表](examples/demo-public-timetable.xlsx) 可用于演示导入

## 本地运行

需要 Java 17 或更新版本、Maven、MySQL 8.0 和 Node.js 20.19+（或 22.12+）。启用 LangChain 时还需要 Python 3.11+。

### 1. 初始化数据库

在仓库根目录连接到开发用的 MySQL 实例。下列命令使用 MySQL 客户端的交互式口令提示。将 `root` 换成可创建数据库和表的数据库账号。

~~~text
mysql --local-infile=0 --default-character-set=utf8mb4 -u root -p
SOURCE database/init.sql;
SOURCE database/demo_seed.sql;
~~~

初始化脚本创建 `icss`。模拟数据脚本加入一个学期和三间教室。应用数据库连接应使用有权读写 `icss` 的账号。

### 2. 启动后端

参考 [.env.example](.env.example) 设置进程环境变量。Spring Boot 从进程环境读取配置。下面是 PowerShell 示例，在仓库根目录执行。

~~~powershell
$env:DB_USERNAME = Read-Host 'MySQL 用户名'
$env:DB_PASSWORD = Read-Host 'MySQL 密码' -MaskInput
$env:JWT_SECRET = Read-Host 'JWT 签名密钥（至少 32 字节）' -MaskInput
$env:ICSS_BOOTSTRAP_ENABLED = 'true'
$env:ICSS_BOOTSTRAP_USERNAME = Read-Host '首次登录用户名'
$env:ICSS_BOOTSTRAP_PASSWORD = Read-Host '首次登录密码（12 到 72 个 UTF-8 字节）' -MaskInput
Set-Location backend
mvn spring-boot:run
~~~

首次启动只在用户表为空时初始化管理员。创建完成后，后续启动可省略三个 `ICSS_BOOTSTRAP_*` 变量。开发配置默认连接本机 MySQL，也可设置 `DB_URL` 指定 JDBC 地址。生产配置需要显式设置 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 和 `JWT_SECRET`。

### 3. 启动前端并导入示例

另开终端，在仓库根目录运行。

~~~sh
cd frontend
npm ci
npm run dev
~~~

打开 [http://localhost:5173](http://localhost:5173)，使用首次启动时创建的账号登录。选择 `2029-2030-1`，先导入模拟教学任务，再导入模拟公共课表。教学任务包含理论、实验、合班和一条已排记录。公共课表包含两条固定安排。

### 4. 可选的智能助手

默认使用模拟助手，无需模型凭证。使用 LangChain 时，进入 `langchain_service` 安装 `requirements.txt`，按 [环境变量模板](langchain_service/.env.example) 设置所选提供商的凭证，再运行下面的命令。将后端 `AGENT_PROVIDER` 设置为 `langchain`。

~~~sh
python -m uvicorn main:app --host 127.0.0.1 --port 8000
~~~

LangChain 的后端登录账号从 `BACKEND_ADMIN_USERNAME` 和 `BACKEND_ADMIN_PASSWORD` 读取。OpenAI、智谱和 Dify 直连模式使用各自的后端 API Key 环境变量。

## Git 历史

`main` 汇合了三个组件的开发历史。其余已清理的分支可在 `history/` 下查看。历史中的凭证、内部资料和个人身份信息已清理，旧提交哈希已更新。

## 许可

本项目采用 [MIT 许可证](LICENSE)。第三方依赖按各自的许可证分发。
