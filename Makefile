.PHONY: up run test down

JAVA25_HOME := $(shell /usr/libexec/java_home -v 25 2>/dev/null)
ifneq ($(JAVA25_HOME),)
export JAVA_HOME := $(JAVA25_HOME)
endif

ifneq ($(shell command -v brew 2>/dev/null),)
export DOCKER_CLI_PLUGIN_EXTRA_DIRS := $(shell brew --prefix)/lib/docker/cli-plugins
endif

DOCKER_HOST ?= $(shell docker context inspect "$$(docker context show)" --format '{{.Endpoints.docker.Host}}')
export DOCKER_HOST
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE := /var/run/docker.sock
COMPOSE := $(shell docker compose version >/dev/null 2>&1 && echo "docker compose" || echo "docker-compose")

up:
	$(COMPOSE) up -d --wait postgres

run:
	./mvnw spring-boot:run

test:
	./mvnw test

down:
	$(COMPOSE) down
