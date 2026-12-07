# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Documentation & Target Architecture

The authoritative design lives in [`docs/`](docs/) (files `1 - Description.md` …
`15 - SDLC & Workflow.md`), which is synced both ways with the GitHub Wiki
(see [`.github/wiki-sync.md`](../.github/wiki-sync.md)).

**The docs describe the target; the code is a transitional monolith.** Key gaps to
be aware of:

| Aspect | `docs/` (intended design) | Current code |
| --- | --- | --- |
| Deployment unit | 5 microservices — Core API, Auth, Messaging, Notification, Moderation | single Quarkus module (`io.github.strogolsky.profinder`) |
| Async / events | RabbitMQ topic exchange + transactional outbox ([`9 - Event Catalog.md`](../docs/9%20-%20Event%20Catalog.md)) | in-process service calls |
| Schema management | Flyway migrations | Hibernate `drop-and-create` (dev) |

When the code and `docs/` disagree, `docs/` is the intended design and the code is
work in progress. The sections below describe the **code as it is today**.

## Build & Test Commands

### Build
```bash
mvn -B clean test-compile -Dmaven.test.skip=true  # Compile only
mvn -B clean package -DskipTests                   # Full build without tests
```

### Testing
```bash
mvn -B test                                         # Run unit tests
mvn test -Dtest=YourTestClass                     # Run single test class
mvn test -Dtest=YourTestClass#testMethod          # Run specific test method
mvn test -Dgroups=api                              # Only the tests of the REST resources (tag `api`, needs Docker)
mvn test -Dgroups=repository                       # Only the tests of the repositories (tag `repository`, needs Docker)
mvn test -DexcludedGroups=api,repository          # Only the unit tests, no Docker
```

### Code Quality
```bash
mvn -B checkstyle:checkstyle                       # Run Checkstyle checks
```

### Start Development Server
```bash
./mvnw quarkus:dev                                # Hot-reload dev mode
```

### Infrastructure
```bash
cp .env.example .env                              # Local secrets (git-ignored), fill in the values
./scripts/generate-dev-keys.sh                    # Throw-away JWT key pair into keys/ (git-ignored)
docker-compose up -d                              # Start all services (PostgreSQL, Elasticsearch, Redis, MinIO, Kibana)
docker-compose --profile sonar up -d sonarqube    # Local SonarQube on :9000 (not part of the plain `up -d`)
./scripts/sonar-local.sh                          # Analyse the code with it: the same rules as SonarCloud, before the push
```

## Codebase Architecture

### Tech Stack
- **Framework:** Quarkus (Java 21) with RESTful API
- **JSON:** Jackson (`quarkus-rest-jackson`): unknown fields are ignored, dates are ISO 8601 strings, `null` fields are written, a nested entity hides what is `@JsonIgnore`; the format is pinned by `JsonFormatTest`
- **Database:** PostgreSQL with Hibernate ORM + Panache; one database and one persistence unit per module (`core_db`, `auth_db`, `messaging_db`), no relation, foreign key or transaction crosses two of them
- **Search:** Elasticsearch 8.15 (indexed documents for Orders & Professionals)
- **Cache:** Redis
- **File Storage:** MinIO (S3-like)
- **Security:** JWT (SmallRye) + BCrypt password hashing
- **Build:** Maven 3.x
- **Deployment:** Docker + Docker Compose

### Project Structure

#### `/src/main/java/io/github/strogolsky/profinder`
Main application code is split into modules, one package per future service (step 1.7.0 of `docs/16`; the boundaries between them are not enforced yet: the modules still call each other's classes, but no entity relates across modules: a reference to another module is a plain `UUID`). Inside a module the classes are grouped by layer, in the sub-packages listed below (`<module>.entity`, `<module>.service`, ...):

- **`core`** — orders, bids (responses), reviews, customer and professional profiles, categories, locations, search (Elasticsearch), file storage (MinIO)
- **`auth`** — `User`, `UserRole`, registration, login, tokens, password recovery, `UserResource` (avatar, email and password changes), `CryptoUtils`
- **`messaging`** — `Chat`, `ChatMessage`, the chat REST resource and the WebSocket `ChatSocket`
- **`notification`** — `MailService`
- **`moderation`** — empty until the Moderation Service is extracted (rc.5 in `docs/16`)
- **`common`** — what belongs to no module and is shared by all: `BaseEntity`/`VersionedEntity`, `VersionCheck`, `UserContext` (who makes the request), the error format (`ApiException`, `ErrorCode`, `ApiExceptionMapper`, `ErrorCodeProcessor`, ...), `validation/` and `PageRequest`; it becomes the `contracts` module in 2.0.0-rc.1

The layers (each is a sub-package of the module that owns the class):

- **`entity/`** — JPA entities (User, Profile with CustomerProfile / ProfessionalProfile, Order, Bid, Chat, ChatMessage, Review, Category, Location)
  - Every entity extends `BaseEntity`: a `UUID id` (v4, `GenerationType.UUID`) and a `Long version` (`@Version`, optimistic locking; hidden from JSON)
  - `User` holds only authentication data (email, password, role, creation time). The personal data (name, phone, location, avatar) and the data of the role live in the profile: `Profile` is abstract (`TABLE_PER_CLASS`), `CustomerProfile` and `ProfessionalProfile` have their own tables and their primary key is the `user_id`. Orders, responses and reviews point at the profiles, chats at the IDs of users (`user1Id`, `user2Id`, `senderId`); the profile keeps the ID of its user as its primary key and its own `createAt`
  - `OrderStatus`, `BidStatus`, `UserRole` enums. `Bid` is the response of a professional to an order (table `bids`, API `/orders/{id}/bids`, `/bids/{id}`); it is not called `OrderResponse` so the name stays free for the DTO of an order
  
- **`resource/`** — REST endpoints following `/api/v1/{endpoint}` path pattern
  - `AuthResource` — Register (`POST /auth/register`), login (`POST /auth/login`), password recovery (`/password-recovery`)
  - `UserResource` — Avatar upload/download, email/password changes (the avatar is kept in the profile)
  - `CustomerResource`, `ProfessionalResource` — Own profile (`GET`/`PATCH /customers/me`, `/professionals/me`: the type is the address), profiles by id; reviews are exposed here (`POST /professionals/{id}/reviews`, `GET .../reviews`, `GET /customers/me/reviews`), bids of a professional (`GET /professionals/{id}/bids`)
  - `ProfessionalSearchResource` — Professional search (`GET /search/professionals`)
  - `OrderResource`, `BidResource` — Job posting & bid workflows (`/orders/{id}/bids`, `/bids/{id}`)
  - `ChatResource` — Chat creation, the current user's chats (`GET /chats/me`) and history; WebSocket communication in `ChatSocket`
  - `LocationResource`, `CategoryResource` — Reference data (`/locations`, `/categories`)

- **`service/`** — Business logic (one service per domain entity)
  - `AuthService` — Registration, JWT token generation, password recovery flows
  - `UserService` — Account creation, email/password changes
  - `ProfileService`, `ProfileFactory` — Creates the profile of a new user by its role (and sets the default location), reads a profile by user id, applies the personal data (name, phone, location) to a profile
  - `OrderService`, `CustomerService`, `ProfessionalService` — CRUD + queries
  - `BidService` — Bid lifecycle (create, approve; the other bids of the order are rejected; one bid per professional per order is also the database constraint `uq_bids_order_professional`, a request that loses the race is `409`)
  - `ChatService`, `ChatMessageService` — Chat session & message persistence
  - `MailService` — Email notifications (via Mailtrap in dev)
  - `TokenService` — JWT token generation (the current user is resolved by `UserContext`, not by this module)
  - `ReviewService` — Review creation and rating aggregation
  - `LocationService`, `CategoryService` — Reference data

- **`repository/`** — Panache repositories extending `PanacheRepositoryBase<Entity, UUID>`
  - Each entity has a corresponding repository with custom query methods

- **`mapper/`** — MapStruct mappers for DTO ↔ Entity conversion
  - Separate mappers per domain (OrderMapper, CustomerMapper, etc.)

- **`socket/`** — WebSocket endpoint for real-time chat (`ChatSocket`)
  - Message encoding/decoding via `ChatMessageEncoder`/`ChatMessageDecoder`

- **`search/`** — Elasticsearch integration
  - `OrderSearchService`, `ProfessionalSearchService` — Query building & execution
  - `OrderSearchMapper`, `ProfessionalSearchMapper` — DTO mapping for search results
  - `OrderIndexInitializer`, `ProfessionalIndexInitializer` — Index schema setup

- **`dto/`** — Data transfer objects for API requests/responses
  - Every class is named by its direction: `*Request` (from the client, carries the `@Valid` annotations) or `*Response` (to the client, no validation): `AuthRequest`/`AuthResponse`, `OrderCreateRequest`/`OrderUpdateRequest`/`OrderResponse`, `BidCreateRequest`/`BidUpdateRequest`/`BidResponse`, `CustomerResponse`, `ProfessionalResponse`, `PageRequest`, `OrderFilterRequest`, etc. (`AvatarData` is an internal holder, not a body)

- **`minio/`** — File storage integration
  - `FileService` — Upload/download avatars to MinIO (max 5 MB, type checked by magic bytes)
  - `FileUploadForm` — Multipart form binding
  - `ImageType` — Magic-byte detection of jpeg, png, gif, webp, heic, heif

- **`exception/`** — one error format for the whole API: a problem of RFC 9457 (`application/problem+json`: `type`, `title`, `status`, `detail`, `instance`, plus the extension member `code`), made by the `quarkus-resteasy-problem` library, which maps the built-in exceptions and hides the message of a server error. `ErrorCode` is the catalog (only the codes the code can return today; the target catalog is in `docs/8`): status, title, default detail, and the `type` URN. `ApiException` extends the library's `HttpProblem`; its subclasses carry their own code and status (`OrderClosedException` `ORDER_CLOSED` 409, `EmailAlreadyRegisteredException` 409, `InvalidCredentialsException` 401, `CategoryRequiredException` `CATEGORY_REQUIRED` 400, `FileTooLargeException` 413, `InvalidFileTypeException` 415, `InvalidResetCodeException` 400, `StaleVersionException` `CONFLICT` 409, `TooManyAttemptsException` 429 + `Retry-After`). `ErrorCodeProcessor` (a `ProblemPostProcessor`) gives the problems of the library (the built-in `BadRequestException`/`ForbiddenException`/`NotFoundException`/`ClientErrorException` (and `StatusConflictException`, 409) the generic code, `type` and `title` of their status (`VALIDATION_ERROR`, `FORBIDDEN`, `NOT_FOUND`, `CONFLICT`), replaces the text the framework makes up (`HTTP 404 Not Found`) with the message of the code, and hides the text of the JSON parser. Failed bean validation is `VALIDATION_ERROR` with `violations` (a list of `field`, `in`, `message`); `ApiExceptionMapper` maps a failed optimistic lock to `CONFLICT`; anything else is `INTERNAL_ERROR` without its message. Never throw `IllegalArgumentException` for a client mistake: it is a `500`

- **`validation/`** — `Limits` (the length and range limits of the input fields from `docs/13`, used by both the DTOs and the entity column lengths, so a value that passes the validation always fits its column), `@NoControlChars` (rejects `U+0000`–`U+001F` and `U+007F`, `multiline = true` allows `\n` and `\t`)

- **`utilits/`** — Shared utilities
  - `CryptoUtils` — Password hashing with BCrypt

#### `/src/main/resources`
Configuration and reference data:
- `application.properties` — Quarkus configuration (DB, JWT keys, Elasticsearch, Redis, MinIO, Mailer). Credentials and key paths are read from environment variables (`DB_PASSWORD`, `MAIL_USERNAME`, `MAIL_PASSWORD`, `MINIO_ACCESS_KEY`, `MINIO_SECRET_KEY`, `JWT_PRIVATE_KEY_PATH`, `JWT_PUBLIC_KEY_PATH`); locally they come from `.env` and `keys/`, both git-ignored
- `import-core.sql`, `import-auth.sql` — SQL scripts loaded on startup into `core_db` and `auth_db` (`%dev` only, with `drop-and-create`; the property is fixed at build time, so build the jar with `-Dquarkus.profile=dev` to get the data)
- `logstash.conf` — Log forwarding config for production

#### `/src/test`
Unit tests (JUnit 5, Mockito + REST Assured):
- Test structure mirrors source structure
- Run with `mvn test`

### Configuration & Profiles
- **Dev Profile** (`%dev.*`)
  - Local PostgreSQL, Elasticsearch, Redis, MinIO, Logstash on localhost
  - The schemas of the three databases are dropped and recreated on startup, `import-*.sql` loaded, SQL logged; `docker/postgres/init-databases.sql` creates the databases when the data directory is empty
  - Swagger UI at `/q/swagger-ui` (included in dev/test builds only)
- **Prod Profile** (`%prod.*`)
  - Docker-internal hostnames (db-core, db-auth, db-messaging, elasticsearch-search, redis, logstash): in prod each module has its own PostgreSQL container (`docker-compose.prod.yml`, no published port); in dev one server holds the three databases
  - MinIO accessible via host.docker.internal from containers
  - Prometheus metrics enabled on `/metrics` endpoint
  - Schema generation `none` (the schema must already exist until Flyway arrives); secrets come from the environment, JWT keys from the paths in `JWT_*_KEY_PATH`

### Security Model
- **Authentication:** JWT verified by SmallRye JWT; endpoints are protected with `@Authenticated` / `@RolesAllowed`
- **Authorization:** Role guards use string roles, e.g. `@RolesAllowed("CUSTOMER")`; ownership/participation is checked in services (chat participants, order owner, response author)
- **Password Hashing:** BCrypt via `CryptoUtils`
- **API Base Path:** `/api/v1/` for all endpoints

### Key Features & Workflows

#### User Registration & Authentication
1. `AuthResource.register()` (`POST /v1/auth/register`) → `AuthService.register()` → create the `User` (hashed password), then its profile by role through `ProfileService`, in a separate transaction (the databases differ); if the profile fails the user is deleted again
2. `AuthResource.login()` (`POST /v1/auth/login`) → `TokenService.generateToken()` returns a JWT with userId and role
3. The current user ID is read from the verified token via `UserContext` (`id()`, `is(userId)`; the implementation `JwtUserContext` in `common.security` is the only class that reads the `SecurityIdentity`), so it costs no call to the auth module or to the database; resources and services never use `SecurityIdentity` directly
4. Deleting a user (`DELETE /customers/me`, `/professionals/me`) fires the event `UserDeleted` (`common.event`) after `auth` committed; `ProfileService` (core) and `ChatService` (messaging) observe it (`AFTER_SUCCESS`, each in its own transaction) and remove the profile and the chats
5. Password recovery (`/v1/auth/password-recovery`): `POST` emails a 6-digit code (always `202`), `PATCH` resets the password; the code is single-use and 5 wrong codes per 15 minutes lock it (`429`). An email is matched exactly as the client sent it (trimmed, never case-folded): `A@x.com` and `a@x.com` are two accounts until the `citext` column of `docs/6` arrives with Flyway

#### Order Lifecycle (Customer → Professional workflow)
1. Customer creates order via `OrderResource.create()` → `OrderService.create()`
2. Professionals browse orders via `OrderResource.getOrders()` (Elasticsearch when filters are set)
3. Professional submits a bid via `OrderResource.createBid()` (`POST /v1/orders/{id}/bids`) → `OrderService.placeBid()`; a closed order returns `409`; the order moves `CREATED` → `CUSTOMER_PENDING`
4. The order owner lists bids (`GET /v1/orders/{id}/bids`) and accepts one via `BidResource.update()` (`PATCH /v1/bids/{id}` with `{"status": "APPROVED", "finalPrice", "finalDeadline"}`; any other status returns `409`)
5. Upon acceptance, the order status becomes `COMPLETED` and the other bids are rejected (there is no `IN_PROGRESS` status; statuses are `CREATED`, `CUSTOMER_PENDING`, `COMPLETED`, `CANCELLED`)
6. An order is updated with `PATCH /v1/orders/{id}` (`OrderResource.update()`, only the sent fields change); `{"status": "CANCELLED"}` cancels it, any other status or an invalid transition returns `409`, a non-owner gets `403`; a customer can review a professional via `POST /v1/professionals/{id}/reviews`

#### Search
- Orders & Professionals indexed in Elasticsearch via `*IndexInitializer` (the indexes are recreated on startup)
- Keyword and location filters are applied only when provided; orders are searchable by title and description and filterable by `categories`; pagination is 1-based everywhere
- Professionals are searched with `GET /v1/search/professionals` (`ProfessionalSearchResource`)
- Index updated on entity create/update via service layer

#### Real-time Chat
- Chat sessions created via `ChatResource.create()`
- WebSocket endpoint at `/v1/chats/{chatId}?token=<JWT>`; only the two participants of the chat may connect. `chatId` arrives as text and is parsed in `ChatSocket` (WebSocket path parameters cannot be `UUID`)
- Messages encoded/decoded as JSON, persisted to DB and forwarded to connected clients

### Testing & Quality Gates
- **Unit Tests:** Run via `mvn test`
- **Checkstyle:** Enforced by `mvn checkstyle:checkstyle` (Phase: verify)
- **CI Pipeline:** GitHub Actions workflow (`.github/workflows/ci.yml`)
  - Compile → Test → Checkstyle → SonarCloud quality gate
  - Artifacts cached across jobs for performance

### Common Patterns & Conventions

1. **Naming:** Endpoints use snake_case resource names (e.g., `/v1/orders`, `/v1/professionals`)
2. **DTOs:** Always use DTOs for API boundaries; entities marked with `@JsonIgnore` for excluded fields. A request and a response are separate classes: `*Request` holds only what the client may send and carries the validation (`OrderCreateRequest`, `BidCreateRequest`, `ReviewCreateRequest`, `*UpdateRequest`), `*Response` is only sent to the client and has no validation. They are `record`s, so an accessor is `request.title()`, not `getTitle()`; a record that holds a secret overrides `toString` to mask it (`AuthRequest`, `ChangePasswordRequest`, `AuthResponse`, ...). `@BeanParam` objects (`PageRequest`, `OrderFilterRequest`, `ProfessionalFilterRequest`) stay classes. A request never carries the fields of the server (`id`, `status`, `version` on create, the owner). A request refers to another entity by its id, never by an entity: the categories of an order or a professional are `categoryIds` (a list of UUIDs), the mapper turns them into id-only references (`CategoryReferences`) and the service stores the real categories (`CategoryService.resolve`: `404` for an unknown id)
3. **Validation:** Jakarta `@Valid` on every request body; limits come from `Limits` (never a literal that could drift from the column length), free text gets `@NoControlChars`, a field of a partial update (`PATCH`) has no `@NotBlank` because it may be missing. A text field is cleaned in the compact constructor with `Text.clean` (trimmed, an empty text is `null`); passwords, codes and tokens are never cleaned. A failure is `400 VALIDATION_ERROR` with `violations`. Pagination is not validated but clamped in `PageRequest` (page ≥ 1, size 1–100, default 20)
4. **Exception Handling:** throw the built-in `jakarta.ws.rs` exceptions where the status is enough, an `ApiException` subclass (with its `ErrorCode`) where the client must tell the error apart from the generic one of the same status; the mapping to the response is centralized (the library, `ErrorCodeProcessor`, `ApiExceptionMapper`), resources do not catch exceptions to build error responses. State-less actions that return nothing (`DELETE`, avatar upload) answer `204`
5. **Logging:** `@Slf4j` from Lombok for structured logging; never log tokens, passwords or reset codes
6. **Dependency injection:** constructor injection with `@RequiredArgsConstructor` and `private final` fields, no `@Inject` fields
7. **Mappers:** DTO ↔ entity mappers are used in resources, services work with entities. Partial updates (`PATCH`) are passed to the service as an entity that holds only the changes (unsent fields are `null`). A text field of a `PATCH` is a plain `String`: not in the JSON or `null` is `null` (keep), a text replaces, an empty text clears a field that is optional (phone, a professional's description) and the service stores it as `null` (`Text.emptyToNull`). The compact constructor only strips it (`Text.strip`), so the empty text survives. A required field (names, and the title, description and price of an order) cannot be cleared: an empty name is `400 VALIDATION_ERROR` (`@Size(min = 1)`), and an empty list of categories is `400 CATEGORY_REQUIRED` (`CategoryRequiredException`, thrown by `ProfessionalService`). There is no `Optional` in a request: an explicit `null` is not told from a missing field. Only mappers that build an internal representation (`*SearchMapper`, entity → Elasticsearch document) are used in services
8. **REST style:** state changes are a `PATCH` of the resource (`{"status": ...}`), not verb sub-resources; `/auth/*` actions are the exception. Everything about the current user is under `/users/me/...` (account: avatar, email, password) or the resource's own `/me` (`/customers/me`, `/professionals/me`, `/chats/me`)
9. **ID Mapping:** Resources and services use `UserContext` to get the current user ID (a `UUID`) from the JWT claims; a role is checked with `@RolesAllowed`
10. **Identifiers and concurrency:** every id is a `UUID` and every path variable is a `UUID` (not a valid UUID → `404`); no `Long` ids. Every response DTO of an editable resource (`OrderResponse`, `BidResponse`, `CustomerResponse`, `ProfessionalResponse`) carries `version`, and the four `PATCH` requests that change such a resource (`/orders/{id}`, `/responses/{id}`, `/customers/me`, `/professionals/me`) must send back the version they read (`400` if missing). The service calls `VersionCheck.require(entity, version)` right after loading the entity and before changing anything; a different version is `StaleVersionException` (`409 CONFLICT`). The mappers take `version` only from a partial update (`toEntity(*UpdateRequest)`) and ignore it when something is created; Hibernate's `@Version` stays as the second line of defence for two overlapping transactions

### Debugging & Development Tips

1. **Database Inspection:**
   - Connect to PostgreSQL: `psql -h localhost -U iarylser -d core_db` (also `auth_db`, `messaging_db`)
   - Elasticsearch UI: http://localhost:5602 (Kibana)
   - MinIO Console: http://localhost:9001

2. **Hot Reload:** Changes in `src/main` auto-compile in dev mode; restart WebSocket connections if needed

3. **JWT Debugging:** Tokens include `sub` (userId, a UUID) and `groups` (role); decode at jwt.io for inspection

4. **Elasticsearch Queries:** Verify index mappings and sample documents via Kibana before debugging search logic

5. **Profile Configuration:** Set `quarkus.profile=dev|prod` to switch profiles; defaults to `dev` in IDE

### References
- Quarkus Docs: https://quarkus.io/guides/
- SmallRye JWT: https://smallrye.io/smallrye-jwt/
- Hibernate Panache: https://quarkus.io/guides/hibernate-orm-panache
- Elasticsearch Java Client: https://www.elastic.co/guide/en/elasticsearch/client/java-api-client/current/
