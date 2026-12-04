# EC Comic — AI-Assisted Automated Code Repair

EC Comic is a manga catalog and parsing service built around an **AI-assisted code-repair architecture**. When an asynchronous parse task fails, an n8n workflow gathers repository context and live source-page evidence, asks Google Gemini to diagnose parser defects, and can apply a constrained source-code patch with a regression test for developer review.

The repair pipeline is designed to keep routine ingestion automated while making code changes reviewable. The model proposes a fix; a repository script validates and applies exact text edits only to allowed files. The workflow does not deploy the change. Developers inspect the diff, run the test suite, and decide whether to build and release it.

## Architecture at a Glance

```text
Book code (form or webhook)
        │
        ▼
n8n intake ── Keycloak auth ── catalog check ── async parse task
                                                    │
                                      parse succeeds│parse fails
                                           ┌────────┴────────┐
                                           ▼                 ▼
                                         Done       Gather code + page context
                                                            │
                                                            ▼
                                                     Gemini diagnosis
                                                            │
                                                            ▼
                                              Structured patch + regression test
                                                            │
                                                            ▼
                                             Allowlisted patch application
                                                            │
                                                            ▼
                                                  Developer review and test
```

The runnable n8n workflow is [`n8n/ec-comic-add-and-parse.json`](n8n/ec-comic-add-and-parse.json); repository context and patch handling live in [`scripts/n8n-autofix.mjs`](scripts/n8n-autofix.mjs).

### AI-Assisted Repair Flow

```mermaid
flowchart TD
    Form["FormTrigger (/form/ec-comic-add-and-parse)"] --> Normalize["NormalizeInput & ValidateCode"]
    Hook["Webhook (POST /webhook/ec-comic/add-and-parse)"] --> Normalize
    Normalize -->|Invalid code| Invalid["InvalidCodeResult"]
    Normalize -->|Valid code| Auth["GetKeycloakToken (OIDC)"]
    Auth --> Catalog["GetBookCatalog & BookAlreadyExists"]
    Catalog -->|New book| Add["AddBook (POST /api/books)"] --> Trigger["TriggerParseTask (POST /api/tasks)"]
    Catalog -->|Existing book| Trigger
    Trigger --> Poll["Polling Loop: WaitBeforePoll (5s) -> GetParseTaskStatus -> CheckTaskStatus"]
    Poll -->|pending / progressing| Poll
    Poll -->|done| Success["ParseSuccessResult"]
    Poll -->|terminate / cancel / error| Err["HandleParseError"]

    subgraph AI["AI-Assisted Parser Repair Pipeline"]
        direction TB
        Err --> Ctx["ReadRepoContext (scripts/n8n-autofix.mjs read-context)"]
        Ctx --> Fetch["FetchBookPage & FetchReaderPage -> PrepareAiPrompt"]
        Fetch --> Agent["AnalyzeAndFixAgent (LangChain AI Agent)"]
        Gemini["GoogleGeminiModel (Google Gemini LLM)"] -.-> Agent
        Agent --> ParseOut["ParseAiOutput (Resilient JSON Parser)"]
        ParseOut --> Gate{"ShouldApplyFix (canAutoFix && edits > 0)"}
        Gate -->|Yes| Patch["EncodePatchPayload -> ApplyFixAndDeploy (apply-only)"]
        Patch --> PatchOk{"Patch applied?"}
        PatchOk -->|Yes| CodeUpdated["PatchReadyForReview"]
        Gate -->|No| ErrOut["ParseErrorResult (Diagnostics + AI analysis)"]
        PatchOk -->|No| ErrOut
    end
```

### Repair Design and Guardrails

When a parse task terminates with an error, the workflow enters the repair branch:

1. **Context Gathering (`ReadRepoContext`, `FetchBookPage`, `FetchReaderPage`, `PrepareAiPrompt`)**
   - Executes `scripts/n8n-autofix.mjs read-context` against the mounted repository to read `ComicService.java`, `application.yml`, and `ComicServiceTest.java`, extract the failing chapter code, and resolve source URL templates dynamically from configuration.
   - Fetches the failing catalog and reader pages and trims the HTML down to high-signal title, chapter-list, and `<script>` snippets so the LLM receives focused evidence without prompt bloat.
2. **AI Diagnosis & Patch Generation (`AnalyzeAndFixAgent` + `GoogleGeminiModel`)**
   - Uses n8n's LangChain AI Agent node (`@n8n/n8n-nodes-langchain.agent`) connected to Google Gemini (`@n8n/n8n-nodes-langchain.lmChatGoogleGemini`, `temperature: 0.1`).
   - Enforces strict engineering guardrails in its system prompt:
     - ** Backward Compatibility**: Never removes, replaces, or weakens existing `READER_RECORD_LAYOUTS` entries or existing catalog/reader parsing rules; new layouts must coexist cleanly without breaking previously supported comics.
     - **Regression Test Generation Requirement**: Whenever `canAutoFix: true` modifies `ComicService.java`, the AI must also append a new `@Test` regression case in `src/test/java/ind/ec/comic/service/ComicServiceTest.java` without altering existing tests.
     - **Safe Abstention**: For transient network failures, 404/deleted titles, or ambiguous external outages, the agent returns `canAutoFix: false` and `edits: []` so repository files remain untouched.
   - Produces a structured JSON object containing `canAutoFix`, `rootCause`, `summary`, and verbatim `search`/`replace` `edits`.
3. **Resilient Output Parsing (`ParseAiOutput`)**
   - Extracts and normalizes the JSON response even if the model wraps output in closed or unclosed markdown fences, preventing structured-output parser failures.
4. **Guarded File Patching (`EncodePatchPayload` -> `ApplyFixAndDeploy`)**
   - Encodes the `edits` array in UTF-8 Base64 and invokes `scripts/n8n-autofix.mjs apply-only`.
   - Enforces a strict file-path allowlist (`src/main/`, `src/test/`, `pom.xml`), blocks path traversal, and preserves original LF/CRLF line endings.
   - **Human review before release**: The `apply-only` command writes the proposed code and test edits to disk. It does not run a build, restart the service, or deploy. Developers review `git diff`, run `mvn test`, and build or deploy only after verification.

### Technology Highlights

- **Application:** Java 17, Spring Boot, Spring Security, Jsoup, REST APIs, asynchronous task management, and read-only WebDAV.
- **Automation:** n8n workflow orchestration for intake, authentication, catalog deduplication, task polling, and failure handling.
- **AI:** LangChain AI Agent node connected to Google Gemini for evidence-based diagnosis and structured patch proposals.
- **Repair controls:** Repository context gathering, abstention for non-code failures, strict edit allowlist, exact search/replace edits, backward-compatibility guidance, and regression-test requirements.
- **Identity and deployment:** Keycloak OIDC integration and Docker Compose support.

The comic catalog, parser, downloader, Web UI, and WebDAV endpoint provide the application context in which the repair workflow operates. The sections below document setup and service capabilities.

### Setting Up the n8n Workflow

1. **Docker prerequisites for n8n**:
   - Mount this repository into your n8n container at `/workspace/EcComic` (read-write so `apply-only` can write proposed patches).
   - On n8n v2.0+, enable the `Execute Command` node by setting `NODES_EXCLUDE=[]` (or removing `n8n-nodes-base.executeCommand` from `NODES_EXCLUDE`).
2. **Import the workflow**:
   - In n8n, import [`n8n/ec-comic-add-and-parse.json`](n8n/ec-comic-add-and-parse.json).
3. **Configure environment placeholders & credentials**:
   - In `NormalizeInput`, update `ecComicBaseUrl`, `keycloakTokenUrl` (replace `<KEYCLOAK_HOST>`), `keycloakClientId`, and `ecComicRepoPath` if your paths differ.
   - In `GetKeycloakToken`, replace `<KEYCLOAK_USERNAME>` and `<KEYCLOAK_PASSWORD>` with a Keycloak user that holds the `system-maintainer` role.
   - In `GoogleGeminiModel`, attach your **Google Gemini (PaLM) API** credential and choose your preferred Gemini model.
4. **Trigger the workflow**:
   - **Browser Form**: Open `http://<n8n-host>:5678/form/ec-comic-add-and-parse` and submit a book `code`.
   - **Webhook**:
     ```sh
     curl -X POST http://<n8n-host>:5678/webhook/ec-comic/add-and-parse \
       -H "Content-Type: application/json" \
       -d '{"code":"1001","title":"","completed":false,"is18Limit":false}'
     ```
5. **Review & deploy AI-generated patches**:
   - When the workflow returns `status: "code_updated"`, inspect the changes, run the full test suite (including the AI-added regression test), and rebuild:
     ```sh
     git diff
     mvn test
     mvn package
     ```

## Run

Requires Java 17 and Maven:

```sh
mvn spring-boot:run
```

On Windows, run `build.bat` from Explorer or a command prompt to test, build `target\ec-comic-1.0.0.jar`, and deploy.

Override the workspace with `COMIC_WORKSPACE` or edit `comic.workspace` in `src/main/resources/application.yml`.

## Run with Docker Compose

Build the executable JAR (runs unit tests), then start the container:

```sh
mvn package
docker compose up -d
```

The compose service mounts `target/ec-comic-1.0.0.jar` read-only and persists manga data in `./comic-workspace` on the host. The API is available on port `8080`.

The Spring Boot process also provides a read-only WebDAV endpoint at `http://<host>:2000/Comic/` for existing clients. It shares the ZIP directory configured by `WEBDAV_ZIPS_PATH` (default `/data/comic-workspace/zips` in Compose) and supports WebDAV `OPTIONS`, `PROPFIND`, `GET`, and `HEAD` requests. Digest credentials default to `test` / `test`; set `WEBDAV_USERNAME` and `WEBDAV_PASSWORD` to override them. Set `WEBDAV_ENABLED=false` to disable WebDAV. The web UI remains on port `8060`; port `2000` must be available for WebDAV.

## Keycloak Authentication

All Web UI pages and `/api/**` endpoints (except `/api/health` and `/api/auth/config`) require Keycloak OIDC authentication (`Authorization: Bearer <JWT>`). The Web UI uses the Keycloak JavaScript adapter with the Authorization Code flow. PKCE is disabled to support browsers accessing the site over a LAN HTTP address; use HTTPS and enable PKCE for deployments beyond a trusted network.

Default configuration in `src/main/resources/application.yml` (overrideable via environment variables):

| Property | Env Var | Default |
|---|---|---|
| `keycloak.enabled` | `AUTH_ENABLED` | `true` |
| `keycloak.url` | `KEYCLOAK_URL` | `http://localhost:3000` |
| `keycloak.realm` | `KEYCLOAK_REALM` | `ec-system-realm` |
| `keycloak.client-id` | `KEYCLOAK_CLIENT_ID` | `ec-comic` |
| `keycloak.issuer-uri` | `KEYCLOAK_ISSUER_URI` | `{url}/realms/{realm}` |
| `keycloak.jwk-set-uri` | `KEYCLOAK_JWK_SET_URI` | `{issuer-uri}/protocol/openid-connect/certs` |

Keycloak Client (`ec-comic`) setup in realm `ec-system-realm`:
- **Client authentication**: Off (Public client)
- **Standard flow**: On. Do not require a PKCE method for this client while PKCE is disabled in the frontend.
- **Valid redirect URIs**: `http://localhost:8080/*`, `http://localhost:8060/*` (or your actual host origin)
- **Web origins**: `+` (or your actual host origin, required for browser token requests)

Role-based access control (Realm or Client roles):
- `system-maintainer`: Full access to all Web UI pages and APIs (add/edit/delete books, parse/download/zip/check, task queue, viewer, ZIP downloads).
- `readonly-user`: Read-only access to home (`/`), book list (`/books.html` without mutation buttons), viewer (`/viewer.html`), and ZIP downloads (`/downloads.html`). Blocked from `/add-book.html`, `/tasks.html`, and all mutation/task APIs (`403 Forbidden`).
- `allow-18-limited`: Required (in addition to `system-maintainer` or `readonly-user`) to view or access books marked `is18Limit: true` in `/api/books`, `/api/tasks`, metadata, and archive endpoints. Users without this role only see `is18Limit: false` entries and receive `403 Forbidden` if accessing an `is18Limit: true` book directly.
- Users without `system-maintainer` or `readonly-user` receive `403 Forbidden` on both the UI and `/api/**` (except `/api/health`, `/api/auth/config`, and `/api/auth/me`).

> Security note: Without PKCE, an authorization code is less protected if intercepted. HTTP also exposes the login session and tokens to anyone able to observe the network traffic. Use this configuration only on a trusted network; HTTPS with PKCE is recommended.

## Web UI

Open `http://localhost:8080/` for the dashboard. The cards link to the manga list, add-manga form, task manager, and ZIP downloads. The list lets you add or edit a title, remove an entry, open a book viewer, and enqueue parse, download, or ZIP tasks. The task manager shows task state and progress, and lets users inspect progressing tasks or cancel active tasks. Incomplete-chapter checks remain available directly from the book list. The viewer lists parsed chapters and page counts, with page buttons that open image previews in a lightbox. ZIP files can be browsed and downloaded from the downloads page or from a book's ZIP-files link.

The code/title catalog is stored in `comic.workspace/book-catalog.json`, including the completion flag (`completed`), 18+ age-limit flag (`is18Limit`, defaulting to `false`), and most recent successful parse/download timestamps. Parsed chapter metadata and downloaded files remain in `books/` and `storage/`. Chapter text files start with a `# ` title line; volume entries use `vol-####.txt`, while numbered chapter filenames remain unchanged. Removing a catalog entry does not delete those files.

## API

Book operations remain available as synchronous endpoints. The task endpoints enqueue parse, download, and ZIP operations in the background and expose state and progress separately.

| Method | Path | Original operation |
|---|---|---|
| GET | `/api/health` | Service health (public) |
| GET | `/api/auth/config` | Keycloak frontend OIDC config (public) |
| GET | `/api/auth/me` | Current authenticated user profile and roles |
| POST | `/api/books/{bookCode}/parse` | Parse book and chapter image metadata |
| GET | `/api/books/{bookCode}/chapters/{chapterCode}/image-urls` | Inspect one chapter's image URLs without parsing the whole book |
| POST | `/api/books/{bookCode}/download` | Download images from saved metadata |
| GET | `/api/books/{bookCode}/download/progress` | Read the current page count and download total |
| GET | `/api/books/{bookCode}/incomplete` | Find chapters with fewer images than metadata |
| POST | `/api/books/{bookCode}/zip` | Zip downloaded chapter folders |
| GET | `/api/books/{bookCode}/archives` | List the book's available ZIP archives |
| GET | `/api/books/{bookCode}/archives/{archiveName}` | Download one ZIP archive |
| POST | `/api/books/index` | Export `zips/index.txt` |
| GET | `/api/books` | List saved manga codes and titles |
| GET | `/api/books/{bookCode}/metadata` | Read saved chapter and image metadata for the book viewer |
| POST | `/api/books` | Add a manga code, title, and optional `completed` / `is18Limit` flags |
| PUT | `/api/books/{bookCode}` | Update a saved title (and optional `completed` / `is18Limit` flags) |
| DELETE | `/api/books/{bookCode}` | Remove a code from the catalog |
| PUT | `/api/books/{bookCode}/completion` | Set the book's completion flag (`completed`) |
| PUT | `/api/books/{bookCode}/is18limit` | Set the book's 18+ age-limit flag (`is18Limit`) |
| GET | `/api/tasks` | List tasks and their state/progress |
| POST | `/api/tasks` | Enqueue a `parse`, `download`, or `zip` task (`bookCode`, `type`) |
| GET | `/api/tasks/{taskId}` | Read one task |
| POST | `/api/tasks/{taskId}/cancel` | Cancel a pending or progressing task |

Task states are `pending`, `progressing`, `done`, `cancel`, and `terminate`. The in-memory task list is cleared when the service restarts.

Example:

```sh
curl -X POST http://localhost:8080/api/books/1001/parse
curl -X POST http://localhost:8080/api/books/1001/download
curl http://localhost:8080/api/books/1001/incomplete
curl -X POST http://localhost:8080/api/books/1001/zip
```

## Source-site configuration

Configure the source endpoints via environment variables (`COMIC_BOOK_URL`, `COMIC_READER_URL`, `COMIC_READER_FALLBACK_URL`, `COMIC_IMAGE_DOMAIN_PREFIX`) or `application.yml`. By default the catalog title is read from `meta[name=name]`, and chapter links use `a.Ch, a.Vol` with chapter codes extracted from element IDs (`c<num>`) or `onclick="cview(...)"` handlers.

The reader adapter recognizes packed chapter tables across multiple record layouts and derives image URLs from their chapter records. If the reader host returns a generic page or changes this format, `/parse` returns HTTP 502 with the returned page title and URL instead of reporting an empty parse as successful.
