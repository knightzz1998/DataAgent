# Docker演示一键部署说明

## 1. 适用场景

本说明用于将当前 DataAgent 项目打包成 Docker 演示环境，并在服务器上一键启动：

- 前端容器
- 后端容器
- MySQL 容器
- 内置库存预测演示数据源

该方案优先服务于“演示可用、启动简单、可快速复现”的目标，不等同于正式生产高可用部署。

## 2. 当前能力

演示版部署具备以下特点：

- MySQL 容器首次启动时自动初始化管理库 `saa_data_agent`
- MySQL 容器同时自动创建业务演示库 `stock_demo`
- 演示库内置 `stock_predict_test` 表和样例序列数据
- 管理库默认导入仓库内置演示配置，可直接看到“库存预测”智能体
- 若本机存在 `scripts/管理端配置全量导出.sql`，可额外生成本地种子文件并在构建 MySQL 镜像时一起打包，从而还原你当前本机的管理端配置快照
- 若导入了当前本机配置快照，系统会保留原有智能体、数据源和模型配置，同时额外补一个 Docker 演示数据源，并默认切换到该演示数据源，保证开箱即用

## 3. 目录说明

- Docker Compose 文件：
  [/Users/wangtianci/Code/work/rebate/data-agent/docker-file/docker-compose-demo.yml](/Users/wangtianci/Code/work/rebate/data-agent/docker-file/docker-compose-demo.yml)
- 服务器镜像启动 Compose 文件：
  [/Users/wangtianci/Code/work/rebate/data-agent/docker-file/docker-compose-demo-release.yml](/Users/wangtianci/Code/work/rebate/data-agent/docker-file/docker-compose-demo-release.yml)
- 前端镜像：
  [/Users/wangtianci/Code/work/rebate/data-agent/docker-file/Dockerfile-frontend](/Users/wangtianci/Code/work/rebate/data-agent/docker-file/Dockerfile-frontend)
- 后端镜像：
  [/Users/wangtianci/Code/work/rebate/data-agent/docker-file/Dockerfile-backend](/Users/wangtianci/Code/work/rebate/data-agent/docker-file/Dockerfile-backend)
- MySQL 演示镜像：
  [/Users/wangtianci/Code/work/rebate/data-agent/docker-file/Dockerfile-mysql-demo](/Users/wangtianci/Code/work/rebate/data-agent/docker-file/Dockerfile-mysql-demo)
- 环境变量示例：
  [/Users/wangtianci/Code/work/rebate/data-agent/docker-file/.env.demo.example](/Users/wangtianci/Code/work/rebate/data-agent/docker-file/.env.demo.example)
- 一键部署脚本：
  [/Users/wangtianci/Code/work/rebate/data-agent/scripts/deploy_docker_demo.sh](/Users/wangtianci/Code/work/rebate/data-agent/scripts/deploy_docker_demo.sh)
- 镜像构建脚本：
  [/Users/wangtianci/Code/work/rebate/data-agent/scripts/build_docker_demo_images.sh](/Users/wangtianci/Code/work/rebate/data-agent/scripts/build_docker_demo_images.sh)
- 本地当前配置导入准备脚本：
  [/Users/wangtianci/Code/work/rebate/data-agent/scripts/prepare_docker_demo_seed.sh](/Users/wangtianci/Code/work/rebate/data-agent/scripts/prepare_docker_demo_seed.sh)
- 发布包导出脚本：
  [/Users/wangtianci/Code/work/rebate/data-agent/scripts/package_docker_demo_bundle.sh](/Users/wangtianci/Code/work/rebate/data-agent/scripts/package_docker_demo_bundle.sh)
- 阿里云镜像仓库发布说明：
  [/Users/wangtianci/Code/work/rebate/data-agent/docs/阿里云镜像仓库发布说明.md](/Users/wangtianci/Code/work/rebate/data-agent/docs/阿里云镜像仓库发布说明.md)

## 4. 快速启动

### 4.1 准备环境变量文件

执行：

```bash
cp docker-file/.env.demo.example docker-file/.env.demo
```

至少需要补充：

- `DATA_AGENT_CHAT_MODEL_API_KEY`
- `DATA_AGENT_EMBEDDING_MODEL_API_KEY`
- `AI_DASHSCOPE_API_KEY`
- `DATA_AGENT_MYSQL_IMAGE`
- `DATA_AGENT_BACKEND_IMAGE`
- `DATA_AGENT_FRONTEND_IMAGE`
- `DATA_AGENT_MYSQL_BASE_IMAGE`
- `DATA_AGENT_JAVA_BUILD_IMAGE`
- `DATA_AGENT_JAVA_RUNTIME_IMAGE`
- `DATA_AGENT_NODE_BASE_IMAGE`
- `DATA_AGENT_NGINX_BASE_IMAGE`

如果聊天模型和嵌入模型使用同一套平台密钥，可按实际情况填写同一个值。

镜像名默认值如下，可直接沿用，也可改成你的私有仓库地址：

- `DATA_AGENT_MYSQL_IMAGE=data-agent-mysql-demo:1.0.0`
- `DATA_AGENT_BACKEND_IMAGE=data-agent-backend-demo:1.0.0`
- `DATA_AGENT_FRONTEND_IMAGE=data-agent-frontend-demo:1.0.0`

例如推送到私有仓库时，可改为：

```bash
DATA_AGENT_MYSQL_IMAGE=registry.example.com/data-agent/mysql-demo:1.0.0
DATA_AGENT_BACKEND_IMAGE=registry.example.com/data-agent/backend-demo:1.0.0
DATA_AGENT_FRONTEND_IMAGE=registry.example.com/data-agent/frontend-demo:1.0.0
```

如果当前机器访问 Docker Hub 较慢，也可以把基础镜像切到你自己的镜像源或私有仓库，例如：

```bash
DATA_AGENT_MYSQL_BASE_IMAGE=your-registry/mysql:8.0.46-debian
DATA_AGENT_JAVA_BUILD_IMAGE=your-registry/eclipse-temurin:17-jdk-jammy
DATA_AGENT_JAVA_RUNTIME_IMAGE=your-registry/eclipse-temurin:17-jdk-jammy
DATA_AGENT_NODE_BASE_IMAGE=your-registry/node:20-alpine
DATA_AGENT_NGINX_BASE_IMAGE=your-registry/nginx:alpine
```

建议 MySQL 基础镜像优先选择 Debian 变体，例如 `mysql:8.0.46-debian`，以兼容较老的 `x86_64` CPU。

### 4.2 本机构建镜像

执行：

```bash
bash scripts/build_docker_demo_images.sh
```

说明：

- 若本机存在 `scripts/管理端配置全量导出.sql`，脚本会先自动生成本地种子 SQL，再构建 MySQL 演示镜像
- 若不存在该导出文件，则回退到仓库内置演示配置
- 后端镜像构建默认通过 Docker 内置的 Maven `settings.xml` 走阿里云公共仓库镜像，减少多仓库元数据扫描导致的构建耗时
- 构建完成后，前后端和 MySQL 三个镜像都会带上 `.env.demo` 中定义的镜像名
### 4.3 启动演示环境

执行：

```bash
bash scripts/deploy_docker_demo.sh up -d --build
```

启动完成后默认访问：

- 前端：`http://服务器IP:3000`
- 后端：`http://服务器IP:8065`
- MySQL：`服务器IP:3306`

如果服务器上 `3000` 或 `8065` 已被占用，可先修改 `docker-file/.env.demo`：

```bash
BACKEND_EXPOSE_PORT=18065
FRONTEND_EXPOSE_PORT=13000
```

再重新执行启动命令。演示环境对外端口不要求必须固定为 `3000/8065`，只要前后端容器内部网络保持默认配置即可。

### 4.4 停止演示环境

执行：

```bash
bash scripts/deploy_docker_demo.sh down
```

### 4.5 清空数据并重新初始化

执行：

```bash
bash scripts/deploy_docker_demo.sh down -v
bash scripts/deploy_docker_demo.sh up -d --build
```

说明：

- MySQL 只有在数据卷为空时才会重新执行初始化脚本
- 如果不带 `-v`，仅停止容器，不会重新导入演示数据

## 5. 默认演示数据说明

默认内置以下业务演示数据：

- 业务库名：`stock_demo`
- 表名：`stock_predict_test`
- 主键字段：`name`
- 序列字段：`series`
- 预测结果字段：`predict`

默认预设问题已经指向该演示表，可以直接在页面点击测试。

## 6. 导入当前本机管理配置

如果你希望把“当前本机 DataAgent 管理端配置”一起打进演示环境，可先在本机执行：

```bash
bash scripts/prepare_docker_demo_seed.sh
```

该脚本会把本地导出的管理配置 SQL 复制到：

```bash
docker-file/local/mysql-init/30-management-export.sql
```

之后再次构建并启动：

```bash
bash scripts/build_docker_demo_images.sh
bash scripts/deploy_docker_demo.sh up -d --build
```

注意：

- 该本地种子文件可能包含模型密钥、数据源账号密码等敏感信息
- 文件已被 `.gitignore` 忽略，不会提交到 Git
- 该方案适合你在本机打镜像后推送到自己的镜像仓库，再由服务器拉取运行

## 7. 服务器发布方式

### 7.1 通过私有镜像仓库发布

推荐流程如下：

1. 在本机准备 `docker-file/.env.demo`
2. 如需当前本机配置快照，先执行 `bash scripts/prepare_docker_demo_seed.sh`
3. 执行 `bash scripts/build_docker_demo_images.sh`
4. 使用 `docker push` 将三个镜像推送到你的私有镜像仓库
5. 将 `docker-file/docker-compose-demo-release.yml` 和 `.env.demo` 放到服务器
6. 在服务器执行：

```bash
docker compose --env-file .env.demo -f docker-compose-demo-release.yml up -d
```

说明：

- 服务器不需要源码，只需要 Docker、Compose、发布用的 Compose 文件和 `.env.demo`
- 这条路径最适合你后续反复迭代镜像并重新发布

### 7.2 通过离线镜像包发布

推荐流程如下：

1. 在本机准备 `docker-file/.env.demo`
2. 如需当前本机配置快照，先执行 `bash scripts/prepare_docker_demo_seed.sh`
3. 执行 `bash scripts/build_docker_demo_images.sh`
4. 执行 `bash scripts/package_docker_demo_bundle.sh --save-images`
5. 将 `docker-file/local/release-bundle` 目录复制到服务器
6. 在服务器加载镜像并启动：

```bash
docker load -i data-agent-demo-images.tar
docker compose --env-file .env.demo -f docker-compose.yml up -d
```

如果只是本机或测试机直接部署，也可以直接使用仓库内的 `docker-compose-demo.yml` 现场构建。

## 8. 发布包内容说明

执行 `bash scripts/package_docker_demo_bundle.sh` 后，默认会生成：

- `docker-compose.yml`
- `.env.demo.example`
- `Docker演示一键部署说明.md`

如果本机已经存在 `docker-file/.env.demo`，脚本还会额外复制一份真实 `.env.demo` 到发布包中，便于服务器直接按当前镜像名、端口和连接参数启动。

说明：

- `.env.demo` 可能包含镜像仓库地址、模型密钥或其他敏感配置
- 该文件只会出现在本地导出的发布包中，不会提交到 Git
- 若准备把发布包发给其他环境或第三方，建议先人工检查 `.env.demo` 内容

## 9. 风险说明

- 仓库内置的是“演示级”部署方案，不是正式生产高可用方案
- 若使用本地配置快照导入功能，镜像可能包含敏感配置，必须使用你自己的私有镜像仓库
- 若不使用本地配置快照，系统会回退到仓库内置演示配置，适合公开演示和快速验证
- 若导入的是当前本机真实业务数据源配置，默认会被保留在管理库中，但“库存预测”智能体会优先切换到 Docker 演示数据源，避免服务器首次启动就依赖外部数据库连通性
