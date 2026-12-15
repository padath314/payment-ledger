.PHONY: up test down

ifneq ($(shell command -v brew 2>/dev/null),)
export DOCKER_CLI_PLUGIN_EXTRA_DIRS := $(shell brew --prefix)/lib/docker/cli-plugins
endif

DOCKER_HOST ?= $(shell docker context inspect "$$(docker context show)" --format '{{.Endpoints.docker.Host}}')
export DOCKER_HOST
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE := /var/run/docker.sock
COMPOSE := $(shell docker compose version >/dev/null 2>&1 && echo "docker compose" || echo "docker-compose")

up:
	$(COMPOSE) up -d --wait postgres

test:
	./mvnw test

down:
	$(COMPOSE) down
