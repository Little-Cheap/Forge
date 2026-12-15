SHELL := /bin/bash
MVN ?= mvn
COMPOSE ?= docker compose -f deploy/compose/docker-compose.yml

.DEFAULT_GOAL := help

.PHONY: help deps deps-down build migrate run up down verify test clean

help:
	@echo "Forge 本地开发命令："
	@echo "  make deps     启动本地依赖（PostgreSQL / Redis / MinIO）"
	@echo "  make build    编译并打包四个服务"
	@echo "  make migrate  执行 cp/audit/rt/kb/ch/gw 数据库迁移（含本地种子）"
	@echo "  make run      后台启动四个服务（local profile）"
	@echo "  make up       deps + build + migrate + run 一条命令拉起全栈"
	@echo "  make verify   健康检查 + 审计/模型网关冒烟验证"
	@echo "  make down     停止服务并关闭依赖"
	@echo "  make test     运行单元测试"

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

test:
	$(MVN) test

clean:
	$(MVN) -q clean
	rm -rf .run
