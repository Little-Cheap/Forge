SHELL := /bin/bash
MVN ?= mvn
COMPOSE ?= docker compose -f deploy/compose/docker-compose.yml

.DEFAULT_GOAL := help

.PHONY: help deps deps-down build migrate run up down verify test clean console console-install console-build console-check mock-mcp

help:
	@echo "Forge 本地开发命令："
	@echo "  make deps     启动本地依赖（PostgreSQL / Redis / MinIO）"
	@echo "  make build    编译并打包四个服务"
	@echo "  make migrate  执行 cp/audit/rt/kb/ch/gw 数据库迁移（含本地种子）"
	@echo "  make run      后台启动四个服务（local profile）"
	@echo "  make up       deps + build + migrate + run 一条命令拉起后端全栈"
	@echo "  make verify   健康检查 + P0-P5 冒烟（含真实 mock MCP 调用/审批/审计）"
	@echo "  make mock-mcp 启动本地 mock MCP Server（127.0.0.1:19090，token=mock-token）"
	@echo "  make console  启动前端控制台（Vite，默认 http://localhost:5173）"
	@echo "  make console-check  前端 lint + 单测 + 生产构建"
	@echo "  make down     停止服务并关闭依赖"
	@echo "  make test     运行后端单元测试"

deps:
	$(COMPOSE) up -d
	./tools/wait-deps.sh

deps-down:
	$(COMPOSE) down

build:
	$(MVN) -q -DskipTests package

migrate: build
	./tools/migrate.sh

run: build
	./tools/run-local.sh

up: deps
	$(MAKE) build
	./tools/migrate.sh
	./tools/run-local.sh

down:
	./tools/stop-local.sh
	$(COMPOSE) down

verify:
	./tools/verify.sh

mock-mcp:
	python3 tools/mock-mcp-server/server.py

test:
	$(MVN) test

console-install:
	cd forge-console && npm ci

console:
	cd forge-console && { [ -d node_modules ] || npm ci; }
	cd forge-console && npm run dev

console-build: console-install
	cd forge-console && npm run build

console-check: console-install
	cd forge-console && npm run lint && npm test && npm run build

clean:
	$(MVN) -q clean
	rm -rf .run
