---
name: data-agent-demo-docker-ops
description: Use when deploying, restarting, or troubleshooting the DataAgent Docker demo on a server, especially when MySQL or Java containers restart repeatedly, ports 3000 or 8065 are occupied, browser access is refused, or older Linux hosts show x86-64-v2 or pthread_create EPERM errors.
---

# DataAgent Docker 演示运维

## 概述

用于这套 DataAgent Docker 演示环境的固定运维流程。  
核心原则是先看容器状态和首条失败日志，再判断是镜像兼容、数据卷残留、端口冲突，还是宿主机运行时兼容问题。

## 何时使用

- 在服务器首次拉起 `docker-compose-demo-release.yml`
- MySQL 容器反复重启或 `unhealthy`
- Backend / Frontend 容器 `Restarting`
- 浏览器访问前端报 `ERR_CONNECTION_REFUSED`
- 宿主机已有服务占用 `3000` / `8065`
- 老服务器出现 `x86-64-v2`、`pthread_create failed (EPERM)`、`host not found in upstream "backend"`

## 固定排查顺序

1. 看整体状态

```bash
sudo docker ps --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}'
```

2. 看首条失败日志，不要只看最后重复报错

```bash
sudo docker logs --tail 200 data-agent-demo-mysql
sudo docker logs --tail 200 data-agent-demo-backend
sudo docker logs --tail 200 data-agent-demo-frontend
```

3. 若浏览器访问失败，先做本机探测

```bash
sudo ss -lntp | grep -E '13000|18065|3000|8065'
curl -I http://127.0.0.1:13000
curl -I http://127.0.0.1:18065/v3/api-docs
```

4. 只有在本机 `curl` 成功、外部浏览器失败时，再考虑防火墙或网络策略

## 常见问题与处理

### 1. MySQL 报 `CPU does not support x86-64-v2`

- 根因：基础镜像指令集要求过高
- 处理：使用 `docker.m.daocloud.io/library/mysql:8.0.46-debian`

### 2. MySQL 报 `data directory has files in it`

- 根因：第一次初始化失败后，数据卷里残留半成品文件
- 处理：

```bash
sudo docker compose --env-file /opt/pro/data-agent/.env.demo -f /opt/pro/data-agent/docker-compose-demo-release.yml down -v --remove-orphans
```

### 3. MySQL 报 `Can't create thread to handle bootstrap (errno: 1)`

- 根因：旧版宿主机 seccomp / runc 与 Debian 12 线程创建不兼容
- 处理：在 MySQL 服务增加 `security_opt: seccomp=unconfined`

### 4. Backend 报 `pthread_create failed (EPERM)`

- 根因：不是简单内存不足，而是 JVM 线程创建被宿主机 seccomp / runc 拦截
- 处理：在 Backend 服务增加 `security_opt: seccomp=unconfined`

### 5. Frontend 报 `host not found in upstream "backend"`

- 根因：Backend 没有成功启动并加入容器网络
- 处理：先修复 Backend；Frontend 会随之恢复

### 6. 端口冲突

- `8065` 被占用：

```bash
BACKEND_EXPOSE_PORT=18065
```

- `3000` 被占用：

```bash
FRONTEND_EXPOSE_PORT=13000
```

不要直接停掉宿主机已有服务，优先改 `.env.demo` 对外端口。

## 推荐启动命令

```bash
sudo docker compose \
  --env-file /opt/pro/data-agent/.env.demo \
  -f /opt/pro/data-agent/docker-compose-demo-release.yml \
  up -d
```

## 推荐复位命令

```bash
sudo docker compose \
  --env-file /opt/pro/data-agent/.env.demo \
  -f /opt/pro/data-agent/docker-compose-demo-release.yml \
  down -v --remove-orphans
```

## 当前实战默认结论

- 若 `frontend` / `backend` 处于 `Restarting`，优先查容器日志，不要先查防火墙。
- 若本机 `curl` 失败，说明是容器或端口映射问题。
- 若本机 `curl` 成功、外部浏览器失败，再排查防火墙、ACL、办公网访问策略。
- 在旧服务器上，`seccomp=unconfined` 是这套演示环境的兼容兜底，不是正式环境长期方案。
