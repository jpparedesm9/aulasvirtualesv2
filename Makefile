# Development shortcuts. Each recipe is a `docker compose`/`pnpm`/`mvnw` command that can be copied and run without `make`.
# Ports (if yours are taken): POSTGRES_PORT, BACKEND_PORT, FRONTEND_PORT (for example `POSTGRES_PORT=55432 make up`).
.DEFAULT_GOAL := help

COMPOSE  := docker compose -f infra/compose.dev.yml
SEED     := FRONTEND_URL=http://demo.localhost:$${FRONTEND_PORT:-3000} infra/dev/seed.sh http://localhost:$${BACKEND_PORT:-8080}
CACHE    := aulasvirtuales-cache
# Asks for confirmation unless YES=1: $(call CONFIRM,message)
CONFIRM   = @[ "$(YES)" = 1 ] || { printf '%s [s/N] ' "$(1)"; read r; case "$$r" in s|S|si|SI) ;; *) echo Cancelado; exit 1;; esac; }
# Node 24 (.nvmrc): uses the current one if it already is and, if not, `nvm use 24` (nvm.sh in $NVM_DIR or ~/.nvm).
NODE24    = { [ "$$(node -v 2>/dev/null | cut -d. -f1)" = v24 ] || { . "$${NVM_DIR:-$$HOME/.nvm}/nvm.sh" >/dev/null 2>&1 && nvm use 24 >/dev/null 2>&1; } || { echo 'Hace falta Node 24: instala nvm y ejecuta `nvm install 24`.' >&2; exit 1; }; }
# Extra arguments to narrow the tests (test and test-docker), for example BACKEND_ARGS=-Dtest=S3ClientsTest FRONTEND_ARGS=src/lib/site
BACKEND_ARGS  ?=
FRONTEND_ARGS ?=
# Backend image in the registry (without tag): REGISTRY_IMAGE=ghcr.io/account/name, otherwise IMAGE_REGISTRY_REPO
# from the environment (the same variable release.sh reads) and, failing that, this project's.
REGISTRY_IMAGE ?= $(or $(IMAGE_REGISTRY_REPO),ghcr.io/jpparedesm9/aulasvirtualesv2-backend)
# WORKERS=media, WORKERS=scorm or WORKERS="media scorm" add the edge Workers (each one from its sibling folder).
ifneq ($(filter media,$(WORKERS)),)
MEDIA_DEPLOY = && cd ../media-worker && pnpm install --frozen-lockfile && pnpm run deploy
endif
ifneq ($(filter scorm,$(WORKERS)),)
SCORM_DEPLOY = && cd ../scorm-worker && pnpm install --frozen-lockfile && pnpm run deploy
endif

.PHONY: help up infra down reset logs ps seed test test-docker check storage-contract e2e-mobile deploy-workers release

help: ## Muestra esta ayuda
	@echo 'Uso: make <objetivo> [YES=1] [WORKERS="media scorm"] [BACKEND_ARGS=...] [FRONTEND_ARGS=...]'; echo 'Publicar imagen: make release TAG=vX.Y.Z [FORCE=1] [REGISTRY_IMAGE=...]'; echo
	@awk 'BEGIN { FS = ":.*## " } /^[a-z0-9-]+:.*## / { printf "  %-15s %s\n", $$1, $$2 }' $(MAKEFILE_LIST)

up: ## Levanta la plataforma completa (Postgres, backend y frontend) y carga los datos de ejemplo
	$(COMPOSE) --profile full up -d --build --wait
	$(SEED)

infra: ## Levanta sólo Postgres (modo híbrido: backend y frontend corren en tu máquina)
	$(COMPOSE) up -d --wait postgres

down: ## Detiene y elimina los contenedores (conserva la base de datos)
	$(COMPOSE) --profile full down

reset: ## Borra contenedores Y la base de datos de desarrollo y vuelve a levantar todo (pide confirmación; YES=1 la omite)
	$(call CONFIRM,Se borrará la base de datos de desarrollo (volumen pgdata). ¿Continuar?)
	$(COMPOSE) --profile full down -v
	$(MAKE) up

logs: ## Sigue los logs (SERVICE=backend para uno solo)
	$(COMPOSE) --profile full logs -f --tail=100 $(SERVICE)

ps: ## Estado de los contenedores
	$(COMPOSE) --profile full ps

seed: ## Carga (o verifica que existan) los datos de ejemplo en el backend en marcha
	$(SEED)

test: ## Pruebas en tu máquina: backend (mvnw verify) y frontend (pnpm test); BACKEND_ARGS/FRONTEND_ARGS las acotan
	cd backend && ./mvnw -B verify $(BACKEND_ARGS)
	cd frontend && pnpm test $(FRONTEND_ARGS)

test-docker: ## Las mismas pruebas dentro de contenedores (sin JDK ni Node en tu máquina; requiere Docker)
	docker run --rm -v "$(CURDIR)":/work -v $(CACHE)-m2:/root/.m2 -v $(CACHE)-backend-target:/work/backend/target -v /var/run/docker.sock:/var/run/docker.sock --add-host host.docker.internal:host-gateway -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -w /work/backend eclipse-temurin:21-jdk ./mvnw -B verify $(BACKEND_ARGS)
	docker run --rm -v "$(CURDIR)":/work -v $(CACHE):/cache -v $(CACHE)-frontend-modules:/work/frontend/node_modules -e CI=true -e COREPACK_HOME=/cache/corepack -e npm_config_store_dir=/cache/pnpm -w /work/frontend node:24 sh -c 'corepack enable && pnpm install --frozen-lockfile && pnpm test $(FRONTEND_ARGS)'

check: test ## Todo lo que debe pasar antes de integrar: test + lint + typecheck + build, y las pruebas y tipos de los Workers de SCORM y de vídeo
	cd frontend && pnpm lint
	cd frontend && pnpm typecheck
	cd frontend && pnpm build
	$(NODE24) && cd scorm-worker && pnpm install --frozen-lockfile && pnpm test && pnpm typecheck
	$(NODE24) && cd media-worker && pnpm install --frozen-lockfile && pnpm test && pnpm typecheck

storage-contract: ## Contrato de almacenamiento contra un bucket real: exige STORAGE_CONTRACT_{ENDPOINT,REGION,BUCKET,ACCESS_KEY,SECRET_KEY,PATH_STYLE}; el bucket debe existir: nada lo crea en un proveedor real (solo contra un MinIO local en localhost/127.0.0.1)
	@missing=; for v in ENDPOINT REGION BUCKET ACCESS_KEY SECRET_KEY PATH_STYLE; do eval "[ -n \"\$$STORAGE_CONTRACT_$$v\" ]" || missing="$$missing STORAGE_CONTRACT_$$v"; done; \
	[ -z "$$missing" ] || { echo "Faltan variables:$$missing" >&2; echo 'Defínelas (STORAGE_CONTRACT_CONDITIONAL_PUT=false es opcional) y vuelve a ejecutar; el bucket debe existir.' >&2; exit 1; }
	$(NODE24) && cd media-worker && pnpm install --frozen-lockfile && pnpm vitest run test/s3-bucket.integration.test.ts
	$(NODE24) && cd scorm-worker && pnpm install --frozen-lockfile && pnpm vitest run test/s3-bucket.integration.test.ts
	cd backend && ./mvnw -B test -Dtest='External*Storage*Test'

e2e-mobile: ## Suite móvil (Pixel 7): reflow a 320 px, WCAG 2.1 en axe y ahorro de datos; con el backend de desarrollo en marcha
	cd frontend && pnpm e2e --project=mobile

deploy-workers: ## Despliega los Workers de Cloudflare (WORKERS=media el de vídeo, WORKERS=scorm el de SCORM, o ambos); pide confirmación, YES=1 la omite
	@echo 'backend primero, Workers después'
	$(call CONFIRM,¿Desplegar los Workers a Cloudflare?)
	$(NODE24) && cd frontend && export CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83 && pnpm install --frozen-lockfile && pnpm cf:build && pnpm cf:deploy:public && pnpm cf:deploy:admin $(MEDIA_DEPLOY) $(SCORM_DEPLOY)

release: ## Construye (linux/amd64) y sube al registro la imagen de una etiqueta: make release TAG=vX.Y.Z [FORCE=1] [REGISTRY_IMAGE=...]
	@[ -n "$(TAG)" ] || { echo 'Uso: make release TAG=vX.Y.Z'; exit 1; }
	IMAGE_REGISTRY_REPO='$(REGISTRY_IMAGE)' infra/bin/release.sh '$(TAG)'$(if $(filter 1,$(FORCE)), --force)
