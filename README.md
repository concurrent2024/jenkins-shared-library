# jenkins-shared-library

Jenkins Shared Library for CI/CD. It provides reusable Declarative Pipelines for application and library builds, multi-stage Docker images (BuildKit), registry push, notifications, and optional build-record / artifact indexing.

## Overview

| Entry | Purpose |
| --- | --- |
| `sharedLibraryWeb` | Application / service builds (Maven, npm web, NestJS, Go, Helm chart, etc.) |
| `sharedLibraryLib` | Library builds (Maven lib, npm lib) |

Example Jenkinsfiles in this repo:

- `Jenkinsfile.web` → `sharedLibraryWeb`
- `Jenkinsfile.Lib` → `sharedLibraryLib`

Pipelines run on agents labeled `buildkit`, checkout project + CI helper repos, build with language-specific Dockerfiles, and push images/artifacts to internal registries (Harbor / Nexus).

## Repository layout

```text
.
├── vars/                         # Pipeline entrypoints (Global Shared Library)
│   ├── sharedLibraryWeb.groovy
│   └── sharedLibraryLib.groovy
├── src/shared/library/
│   ├── GlobalVars.groovy         # Build type constants
│   └── common/                   # Helpers (Buildkit, DingTalk, Postgres, Viking/TOS, …)
├── dockerfiles/                  # Multi-stage Dockerfiles used by BuildKit
│   ├── maven/
│   ├── npm/
│   └── golang/
├── resources/                    # Maven settings, npmrc, gitconfig, SQL schemas
├── Jenkinsfile.web
└── Jenkinsfile.Lib
```

### Build types (`GlobalVars`)

- `maven` / `maven-lib`
- `npm-web` / `npm-lib`
- `golang`
- `python`
- `flutter-web`

### Dockerfiles

| Path | Use |
| --- | --- |
| `dockerfiles/maven/Dockerfile` | Standard Spring Boot / Maven JAR image |
| `dockerfiles/maven/Dockerfile.withFrontend` | Maven + in-repo frontend (e.g. `admin-web`); requires Node in the Maven build image if `pom` runs `npm` |
| `dockerfiles/maven/Dockerfile.Monorepo` | Maven monorepo layout |
| `dockerfiles/maven/Dockerfile.lib` | Maven library publish flow |
| `dockerfiles/npm/Dockerfile.web` | Frontend / static web image |
| `dockerfiles/npm/Dockerfile.nestjs` | NestJS runtime image |
| `dockerfiles/npm/Dockerfile.lib` | npm library publish flow |
| `dockerfiles/golang/Dockerfile` | Go service image |
| `dockerfiles/golang/Dockerfile.Kratos` | Go Kratos service image |

## Jenkins setup

1. **Manage Jenkins → System → Global Pipeline Libraries**
   - Name: `jenkins-shared-library` (must match `@Library('jenkins-shared-library@…')`)
   - SCM: this Git repository
   - Default version: e.g. `develop`
   - Load implicitly: optional

2. Create a job whose Jenkinsfile loads the library and calls an entry:

```groovy
@Library('jenkins-shared-library@develop') _

def map = [:]
// Optional overrides, e.g. map.build_num_keep = '30'

sharedLibraryWeb(map)   // or sharedLibraryLib(map)
```

3. Ensure agent label `buildkit` exists and Jenkins credentials referenced by the pipelines are configured (examples used in code):
   - `gitlab-rd` / `gitlab-rd-push-api` — Git
   - `registry-sh` / `harbor-old` — container registry
   - `nexus-sh` — Nexus
   - `ci-postgres` — build records (when `PG_ENABLE=true`)
   - Volcengine / Viking credentials when artifact indexing is enabled

## Webhook triggers

Pipelines use Generic Webhook Trigger tokens (see each `vars/*.groovy`). Point GitLab / GitHub webhooks at Jenkins Generic Webhook Trigger with the matching token so pushes can start builds.

## Optional integrations

- **DingTalk** — build notifications (`DingTalkRobot`)
- **PostgreSQL** — CI build records (`BuildRecordReporter` / `PostgresClient`, schema under `resources/sql`)
- **Viking Knowledge Base + TOS** — artifact sync / indexing (`VikingClient`, `TosClient`, …); controlled by `VIKING_ENABLE`

## Local development notes

- Prefer changing pipelines under `vars/` and helpers under `src/shared/library/common/`.
- Dockerfiles are consumed by BuildKit during CI; keep `ARG IMAGE_BUILD` / `IMAGE_RUNTIME` so build and runtime base images stay configurable.
- For Maven projects that embed a frontend via `exec-maven-plugin`, use a build image that includes the required Node version (or `Dockerfile.withFrontend` with a Node-capable Maven builder).

## License

Internal use.
