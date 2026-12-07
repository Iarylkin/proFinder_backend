# ProFinder — API Specification

- **Version:** 1.22
- **Date:** 2026-12-07
- **Status:** Stable
- **Purpose:** Every REST endpoint across the 5 services (path, method, auth, request/response shape) plus the Error Catalog those endpoints reference. The Error Catalog lives here (not as its own file) because error codes only exist to serve API responses.

Referenced from [Documentation Roadmap.md](Documentation%20Roadmap.md) (Block B, Tier 1 — "API Specification" + "Error Catalog", now one item). Endpoints are organized by service (Core API, Auth, Messaging, Notification, Moderation), matching [3 - System Design.md](3%20-%20System%20Design.md) and the Controller classes in [7 - Application Classes.md](7%20-%20Application%20Classes.md).

---

## Conventions
---

- **Base path:** every endpoint in this document is relative to **`/api/v1`** (e.g. "Orders" table's `POST /orders` really means `POST /api/v1/orders`) — not repeated on every row to keep the tables scannable. `/v1` doesn't imply a future `/v2` will ever coexist ([API versioning is still "current version only"](2%20-%20Requirements.md) — this is just a stable label, the same way Stripe/GitHub keep `/v1` without running two versions side by side). Since resource names don't collide across services (`orders`/`reviews`/`reports` vs `auth/*` vs `chats`/`messages` vs `notifications` vs `moderation/*`), Nginx can route by path under the same `/api/v1` prefix without a separate per-service segment.
- **Exception:** the Health endpoints at the bottom of each service section are framework-level (`/q/health/*`, Quarkus `smallrye-health` convention) and are **not** under `/api/v1` — they're infrastructure routes the LB polls directly, not versioned business API.
- **Error body:** a problem of [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) (`application/problem+json`), shown below.
- **Pagination:** offset-style, `page`/`size` query params, default 20, `page_size_max` = 100 (matches [FR-Search-10](2%20-%20Requirements.md) and every other "20/page" mention across file 4).
- **Auth:** `Authorization: Bearer <JWT>` header. Endpoints marked "public" need none.
- **Money:** all amounts are plain `numeric`, USD, no `currency` field ([A5 decision](Documentation%20Roadmap.md)).
- **Dates:** ISO 8601 timestamps, no per-user timezone conversion ([A5 decision](Documentation%20Roadmap.md)).
- **Partial update (`PATCH`):** a field that is not in the body keeps its value. `null` is the same as not sent. An optional text field (phone, a professional's description) sent as an empty text `""` is **cleared**; a required field (first name, last name, the categories of a professional, the title, description and price of an order) cannot be cleared, only replaced. Every `PATCH` of a resource also carries its `version` (`409 CONFLICT` if it is stale).
- **Identifiers:** every id is a **UUID** (v4, random). Generated application-side (Hibernate `GenerationType.UUID`), never DB-default, so the id exists before flush and travels in the outbox row. The built-in generator is used instead of a time-ordered v7: it needs no extra library or custom generator, and the better index locality of v7 does not matter at the expected size. The column type is `uuid` either way, so v7 can be adopted later without a schema change. A path segment that is not a UUID returns `404`.
- **Enums are returned raw, never localized.** The API always emits the machine token — `status: "ACTIVE"`, `reason: "NO_SHOW"`, `decision: "CONTENT_REMOVED"` — and never a display string. Turning a token into human text is the **client's** job, via its own i18n bundle keyed `enum.<enum_name>.<value>` (e.g. `enum.report_reason.NO_SHOW`). MVP ships English only ([NFR-UX-4](2%20-%20Requirements.md)); adding locales later changes nothing in the API contract. This keeps responses locale-independent (so cacheable) and keeps `Accept-Language` out of the service layer. Free-text the server composes for storage — notification `title`/`body` rows — is rendered at write time from server-side templates and is a separate concern from enum values on the wire.
- **Load balancer (decided 2026-09-05):** every service sits behind the Nginx LB from [3 - System Design.md § Nginx Gateway](3%20-%20System%20Design.md) — fixed the "not needed" contradiction in [2 - Requirements.md](2%20-%20Requirements.md) NFR-Scale-1/2. Practically, this means:
  - Every REST endpoint below must stay **stateless** — no server-side session, no sticky-session requirement. This already holds: auth is a locally-verified JWT, rate limits/denylist live in Redis, everything else in PostgreSQL — any instance can serve any request.
  - Each service exposes `GET /q/health/live` and `GET /q/health/ready` (Quarkus `smallrye-health`, no auth) for the LB's health checks — an instance that can't reach PostgreSQL/Redis/MinIO reports `DOWN` so the LB stops routing to it.
  - **Exception: Messaging Service's WebSocket** is a stateful connection — round-robin alone breaks it. **Already implied by [3 - System Design.md § Redis](3%20-%20System%20Design.md)**, which lists "WebSocket state" as a Redis use case: the fix is **Redis Pub/Sub, not LB sticky sessions** — see the Messaging Service section below for the mechanism.


## Endpoints
---

Each Controller class in [7 - Application Classes.md](7%20-%20Application%20Classes.md) becomes one subsection below.

### Core API (port 8080)
---

Every endpoint below requires `Authorization: Bearer <JWT>` unless marked **public**. "Owner" means the authenticated user's id matches the resource's `customer_id`/`professional_id`/`author_id`.

#### Orders
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /orders` | Customer | `OrderCreateRequest {category_id, title, description, budget_min?, budget_max?, city, preferred_date?}` | `201 OrderResponse` (status `DRAFT`) | `VALIDATION_ERROR`, `EMAIL_NOT_VERIFIED` |
| `PATCH /orders/{id}` | Customer, owner | `OrderUpdateRequest` (partial: any field from create, plus `status` and `expires_at`) + `version`. `status: ACTIVE` publishes a `DRAFT` order, `status: CLOSED` closes it, a later `expires_at` extends it | `200 OrderResponse` | `VALIDATION_ERROR`, `FORBIDDEN`, `NOT_FOUND`, `CONFLICT`, `ORDER_NOT_DRAFT`, `EMAIL_NOT_VERIFIED`, `ORDER_CLOSED` (editing or extending a `CLOSED` order, or closing it twice) |
| `DELETE /orders/{id}` | Customer, owner | — | `204` | `ORDER_NOT_DRAFT`, `NOT_FOUND`, `FORBIDDEN` |
| `GET /orders/{id}` | any authenticated | — | `200 OrderResponse` | `NOT_FOUND` |
| `GET /orders` | any authenticated | Customer: `?status=` (own orders, any status). Professional: `?category_id=&city=&budget_min=&budget_max=&page=&size=` (browse `ACTIVE` in their own categories/cities) | `200 { items: OrderListItemResponse[], page, size, total }` | `VALIDATION_ERROR` |

State changes are `PATCH`es of the order: there are no `/publish`, `/close` or `/extend` sub-resources. A status the order cannot reach from its current one returns `409`.

#### Responses
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /orders/{id}/bids` | Professional, `profile_status=ACTIVE` | `BidCreateRequest {quote_price, message?}` | `200/201 BidResponse` (upsert — 201 on first submit, 200 on edit) | `VALIDATION_ERROR`, `ORDER_CLOSED`, `ORDER_EXPIRED`, `PROFILE_INCOMPLETE`, `EMAIL_NOT_VERIFIED`, `NOT_FOUND` |
| `GET /orders/{id}/bids` | Customer, owner | `?sort=newest\|price\|rating&page=&size=` | `200 { items: BidResponse[] (incl. professional summary), page, size, total }` | `FORBIDDEN`, `NOT_FOUND` |

#### Reviews
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /reviews` | any authenticated | `ReviewCreateRequest {reviewee_id, rating, text?, photo_file_ids?[]}` | `200/201 ReviewResponse` (upsert, `reviewer_role` derived from caller's own role) | `VALIDATION_ERROR`, `EMAIL_NOT_VERIFIED`, `NOT_FOUND` (reviewee) |
| `PATCH /reviews/{id}` | author | `{rating?, text?}` | `200 ReviewResponse` | `VALIDATION_ERROR`, `FORBIDDEN`, `NOT_FOUND` |
| `DELETE /reviews/{id}` | author or Moderator | — | `204` | `FORBIDDEN`, `NOT_FOUND` |
| `GET /users/{id}/reviews` | **public** | `?direction=CUSTOMER\|PROFESSIONAL&page=&size=` | `200 { items: ReviewResponse[], page, size, total }` | `NOT_FOUND` |
| `POST /reviews/{id}/replies` | the reviewed professional, or the original customer replying back | `ReviewReplyCreateRequest {text}` | `201 ReviewReplyResponse` | `VALIDATION_ERROR`, `FORBIDDEN` (review is `PROFESSIONAL`-direction — no replies allowed), `NOT_FOUND` |

> **Open question (reviews):** may one customer review the same professional more than once? The table says `POST /reviews` is an upsert (a second review replaces the first), but the current code creates a new review every time and nothing limits them, so one customer can pull the rating of a professional up or down at will. To decide: one review per (customer, professional) as an upsert, or one review per completed order (`order_id` in the request). The API tests do not fix this behaviour until it is decided.

#### Profiles & Categories
---

Each role has its own `/…/me` endpoints: the type of the profile is the address, the server never guesses it from the account.

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `GET /customers/me` | `CUSTOMER` | — | `200 CustomerResponse` | — |
| `PATCH /customers/me` | `CUSTOMER` | `CustomerUpdateRequest` (name, phone, city, bio…) + `version`; an optional text field sent as `""` is cleared | `200 CustomerResponse` | `VALIDATION_ERROR`, `CONFLICT` |
| `GET /professionals/me` | `PROFESSIONAL` | — | `200 ProfessionalResponse` | — |
| `PATCH /professionals/me` | `PROFESSIONAL` | `ProfessionalUpdateRequest` (name, phone, bio, categories, cities, rate…) + `version`; an optional text field sent as `""` is cleared; an empty `categories` list is `CATEGORY_REQUIRED` | `200 ProfessionalResponse` | `VALIDATION_ERROR`, `CATEGORY_REQUIRED`, `CITY_REQUIRED`, `CONFLICT` |
| `GET /professionals/{id}` | **public** | — | `200 ProfessionalResponse` (public view: bio, categories, cities, rate, experience, portfolio, rating) | `NOT_FOUND` |
| `GET /customers/{id}` | any authenticated | — | `200 CustomerPublicResponse` (public view: display name, city, member since — **no** email or phone; there is no customer list endpoint) | `NOT_FOUND` |
| `GET /categories` | **public** | — | `200 CategoryResponse[]` (flat list) | — |
| `POST /categories` | Moderator, `SENIOR` | `{name}` | `201 CategoryResponse` | `VALIDATION_ERROR`, `FORBIDDEN` |
| `PATCH /categories/{id}` | Moderator, `SENIOR` | `{name}` | `200 CategoryResponse` | `VALIDATION_ERROR`, `FORBIDDEN`, `NOT_FOUND` |
| `DELETE /categories/{id}` | Moderator, `SENIOR` | — | `204` | `FORBIDDEN`, `NOT_FOUND`, `CONFLICT` (still referenced by an order or a professional) |
| `POST /users/me/portfolio` | Professional | multipart: file + `caption?` | `201 PortfolioPhotoResponse` | `FILE_TOO_LARGE`, `INVALID_FILE_TYPE`, `STORAGE_UNAVAILABLE`, `VALIDATION_ERROR` |
| `DELETE /users/me/portfolio/{id}` | Professional, owner, or Moderator | — | `204` | `FORBIDDEN`, `NOT_FOUND` |

#### Reports & Moderation
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /reports` | any authenticated | `ReportCreateRequest {reported_user_id, reason, description, evidence?[]}` | `201 ReportResponse` | `CANNOT_REPORT_SELF`, `DUPLICATE_REPORT`, `VALIDATION_ERROR`, `NOT_FOUND` |
| `GET /reports` | Moderator | `?status=&page=&size=` | `200 { items: ReportResponse[], page, size, total }` | `FORBIDDEN` |
| `POST /reports/{id}/decision` | Moderator | `ReportDecisionRequest {decision, suspension_days?, notes?}` | `200 ReportResponse` | `VALIDATION_ERROR`, `MODERATION_TARGET_NOT_VERIFIED`, `NOT_FOUND`, `FORBIDDEN` |
| `POST /ban-appeals` | the banned user | `{text?}` | `201 BanAppealResponse` | `APPEAL_WINDOW_EXPIRED`, `APPEAL_ALREADY_EXISTS`, `FORBIDDEN` |
| `POST /ban-appeals/{id}/decision` | Moderator (≠ banning moderator) | `{outcome: UPHELD\|REJECTED, notes?}` | `200 BanAppealResponse` | `SAME_MODERATOR_REVIEW`, `VALIDATION_ERROR`, `NOT_FOUND`, `FORBIDDEN` |
| `POST /users/{id}/block` | any authenticated | — | `204` | `VALIDATION_ERROR` (self-block), `NOT_FOUND` |
| `DELETE /users/{id}/block` | any authenticated | — | `204` | `NOT_FOUND` |

#### Search
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `GET /search/professionals` | **public** | `?q=&category_id=&city=&rating_min=&price_min=&price_max=&experience=&available=&sort=recommended\|rating\|price\|newest\|popularity&page=&size=` | `200 { items: SearchResultCardResponse[], page, size, total }` | `SEARCH_UNAVAILABLE`, `VALIDATION_ERROR` |

#### Files
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /files` | any authenticated | multipart: file + `purpose` + `attached_to_id?` | `201 FileUploadResponse {id, url}` | `FILE_TOO_LARGE`, `INVALID_FILE_TYPE`, `STORAGE_UNAVAILABLE`, `VALIDATION_ERROR` |
| `GET /files/{id}` | **public** for avatar/portfolio; owner/Moderator for review/report evidence | — | `302` redirect to the MinIO object URL | `NOT_FOUND`, `FORBIDDEN` |
| `DELETE /files/{id}` | owner or Moderator | — | `204` | `FORBIDDEN`, `NOT_FOUND` |

#### Account
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `DELETE /users/me` | any authenticated | — | `204` (soft-delete: login disabled, profile hidden, PII scrubbed, ACTIVE orders auto-closed; 30-day grace) | `ACCOUNT_DELETION_BLOCKED` |

Reactivation has **no endpoint** — logging in via `POST /auth/login` during the 30-day grace window
silently restores the account (`account.reactivated`). See
[10 - Sequence Diagrams.md § E2](10%20-%20Sequence%20Diagrams.md) and
[4 - Business logic.md § Account Deletion](4%20-%20Business%20logic.md#account-deletion).

#### Health (no auth, used by the load balancer)
---

| Endpoint | Response |
|---|---|
| `GET /q/health/live` | `200` if the JVM is up |
| `GET /q/health/ready` | `200` only if PostgreSQL, Redis, MinIO, and Elasticsearch are all reachable — else `503`, LB stops routing here |


### Auth Service (port 8081)
---

Source: [7 - Application Classes.md § 2. Auth Service](7%20-%20Application%20Classes.md), [4 - Business logic.md § Authentication & Registration](4%20-%20Business%20logic.md#authentication--registration).

#### Registration & Verification
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /auth/register` | **public** | `RegisterRequest {email, password, display_name, role}` | `201 {user_id, email, status: PENDING_VERIFICATION}` | `VALIDATION_ERROR`, `EMAIL_ALREADY_REGISTERED` |
| `POST /auth/verify-email` | **public** | `VerifyEmailRequest {token}` | `200 {status: ACTIVE}` | `VERIFICATION_TOKEN_INVALID` |
| `POST /auth/resend-verification` | authenticated (`PENDING_VERIFICATION` account) | — (uses JWT `sub`) | `202` (email queued) | `RESEND_TOO_SOON` |
| `POST /auth/forgot-password` | **public** | `ForgotPasswordRequest {email}` | `202` — **always**, whether or not the email exists, to avoid leaking which emails are registered | `VALIDATION_ERROR` |
| `POST /auth/reset-password` | **public** | `ResetPasswordRequest {token, new_password}` | `200` | `RESET_TOKEN_INVALID`, `VALIDATION_ERROR` |

#### Login & OAuth
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /auth/login` | **public** | `LoginRequest {email, password, role}` (the role the account was registered with; another role is `INVALID_CREDENTIALS`) | `200 LoginResponse {access_token, refresh_token, user: {id, role, status}}` — succeeds even if `SUSPENDED`/`BANNED` (they can still log in to see their status/file an appeal per [4 - Business logic.md § Report Workflow](4%20-%20Business%20logic.md#report-workflow)); logging in while `DELETED` triggers reactivation (`account.reactivated`) | `INVALID_CREDENTIALS`, `ACCOUNT_LOCKED`, `VALIDATION_ERROR` |
| `GET /auth/{provider}/login` | **public** | `?role=CUSTOMER\|PROFESSIONAL` (required for a new account) | `302` to the provider; the role travels in the signed `state`. Only `google` in MVP | `VALIDATION_ERROR` |
| `GET /auth/{provider}/link` | authenticated | — | `302` to the provider, to add another way to sign in to the current account | — |
| `GET /auth/{provider}/callback` | **public** (OAuth redirect) | `?code=&state=` | `200 LoginResponse`. A new identity creates the account **and its profile** with the role from `state` (display name and avatar from the provider profile); a known identity just signs in; a new identity with a verified email that matches an existing account is linked to it; in link mode it is added to the current account | `VALIDATION_ERROR`, `ACCOUNT_NOT_FOUND`, `PROVIDER_EMAIL_REQUIRED`, `IDENTITY_ALREADY_LINKED` |
| `DELETE /auth/identities/{provider}` | authenticated | — | `204` | `LAST_LOGIN_METHOD` |

#### Sessions & Tokens
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /auth/refresh` | **public** (refresh token carries the identity) | `RefreshRequest {refresh_token}` | `200 TokenPairResponse {access_token, refresh_token}` (rotation — old refresh token invalidated) | `REFRESH_TOKEN_INVALID`, `REFRESH_TOKEN_REUSED` |
| `POST /auth/logout` | authenticated | `{refresh_token}` | `204` (revokes that one token) | — |
| `POST /auth/logout-all` | authenticated | — | `204` (revokes every refresh token + sets the Redis denylist) | — |

#### Health (no auth, used by the load balancer)
---

| Endpoint | Response |
|---|---|
| `GET /q/health/live` | `200` if the JVM is up |
| `GET /q/health/ready` | `200` only if PostgreSQL and Redis are reachable — else `503` |


### Messaging Service (port 8082)
---

Source: [7 - Application Classes.md § 3. Messaging Service](7%20-%20Application%20Classes.md), [4 - Business logic.md § Messaging & Communication](4%20-%20Business%20logic.md#messaging--communication), [3 - System Design.md § Messaging Service ↔ Clients](3%20-%20System%20Design.md).

#### WebSocket ↔ Load Balancer: Redis Pub/Sub, not sticky sessions
---

[3 - System Design.md § Redis](3%20-%20System%20Design.md) already lists "WebSocket state" as a Redis use case — that's the mechanism, made explicit here:

- On connect, an instance subscribes to the Redis Pub/Sub channel `ws:user:{user_id}` for the connecting user. On disconnect, it unsubscribes.
- To deliver a message, **any** instance simply `PUBLISH`es to `ws:user:{recipient_id}` — Redis fans it out to whichever instance(s) currently hold a live subscription for that user, no lookup table needed.
- This also gets multi-device support "for free": [4 - Business logic.md § Sessions & Tokens](4%20-%20Business%20logic.md#sessions--tokens) already allows simultaneous sessions from multiple devices — each device's socket (possibly on different LB-routed instances) just subscribes to the same `ws:user:{id}` channel, and a `PUBLISH` reaches all of them.
- **No LB session affinity is needed.** A reconnect can land on any instance and just re-subscribes.
- **Reconnection / missed messages:** Pub/Sub doesn't replay history — on reconnect the client calls `GET /chats/{id}/messages?after={last_seen_message_id}` (REST, below) to catch up. This is also the documented WebSocket-unavailable fallback ([3 - System Design.md](3%20-%20System%20Design.md): "Fallback: HTTP polling if WebSocket unavailable").

#### WebSocket Protocol
---

- **Endpoint:** `wss://.../api/v1/ws/messages?access_token={JWT}` — token passed as a query param (browsers can't set an `Authorization` header on the WS upgrade request); validated the same way as REST (local signature check + Redis denylist) before the upgrade completes.
- **Message envelope** (JSON, both directions):

| Direction | Type | Payload |
|---|---|---|
| client → server | `message.send` | `{chat_id, text}` |
| client → server | `message.delivered` | `{message_id}` — client ack on receipt |
| client → server | `message.read` | `{message_id}` — client ack on read |
| server → client | `message.new` | `{message: MessageResponse}` |
| server → client | `message.status` | `{message_id, status: DELIVERED\|READ}` — pushed to the **sender** when the recipient acks |
| server → client | `error` | `{code, message}` — same codes as the REST [Error Catalog](#error-catalog) |

#### REST (history + fallback)
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `GET /chats/me` | any authenticated | `?page=&size=` | `200 { items: ChatResponse[], page, size, total }` | — |
| `GET /chats/{id}/messages` | participant (customer or professional on that chat) | `?after=&page=&size=` | `200 { items: MessageResponse[], page, size, total }` | `FORBIDDEN`, `NOT_FOUND` |
| `POST /chats/{id}/messages` | participant | `SendMessageRequest {text}` — HTTP fallback when WebSocket is unavailable | `201 MessageResponse` | `VALIDATION_ERROR`, `USER_BLOCKED`, `FORBIDDEN`, `NOT_FOUND` |
| `DELETE /messages/{id}` | sender | — | `204` (hides immediately in UI; hard-deleted after the moderator-review grace period) | `FORBIDDEN`, `NOT_FOUND` |

Note: `POST /chats/{id}` to create/get a chat doesn't exist as its own endpoint — a chat is implicitly `getOrCreate()`'d the first time a customer messages a professional (via `POST /chats/{id}/messages` where `{id}` is actually keyed by the `(customer_id, professional_id)` pair, or a dedicated `POST /chats {professional_id}` starter call — left as an implementation detail, not a design decision, since [4 - Business logic.md § Chat Model](4%20-%20Business%20logic.md) already settled that a chat is keyed by the pair, not an order).

#### Health (no auth, used by the load balancer)
---

| Endpoint | Response |
|---|---|
| `GET /q/health/live` | `200` if the JVM is up |
| `GET /q/health/ready` | `200` only if PostgreSQL and Redis are reachable — else `503` |


### Notification Service (port 8083)
---

Source: [7 - Application Classes.md § 4. Notification Service](7%20-%20Application%20Classes.md), [4 - Business logic.md § Notifications](4%20-%20Business%20logic.md#notifications).

#### Notifications & Preferences
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `GET /notifications` | any authenticated | `?is_read=&page=&size=` | `200 { items: NotificationResponse[], page, size, total, unread_count }` | — |
| `POST /notifications/mark-read` | any authenticated | `{ids: uuid[]}` | `204` | `VALIDATION_ERROR` |
| `POST /notifications/mark-all-read` | any authenticated | — | `204` | — |
| `GET /users/me/notification-preferences` | any authenticated | — | `200 NotificationPreferenceResponse[]` (the `(event_type, channel, enabled)` matrix; missing cells default `enabled: true`) | — |
| `PATCH /users/me/notification-preferences` | any authenticated | `[{event_type, channel, enabled}]` | `200` (updated matrix) | `VALIDATION_ERROR` |

#### Device Tokens & Push
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /users/me/device-tokens` | any authenticated | `DeviceTokenRegisterRequest {token, platform}` | `200/201` (upsert on `token`) | `VALIDATION_ERROR` |
| `DELETE /users/me/device-tokens/{id}` | owner | — | `204` | `FORBIDDEN`, `NOT_FOUND` |

#### Email Delivery
---

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `GET /unsubscribe` | **public** (token from the email link) | `?token=&event_type=` (`event_type=all` for the global footer link) | `200` (confirmation) | `VALIDATION_ERROR` (invalid/expired token) |

No endpoint triggers a send directly — email/push/in-app delivery is entirely event-driven (RabbitMQ consumers in [7 - Application Classes.md § 4.4 Event Consumption](7%20-%20Application%20Classes.md), not part of the REST surface).

#### Health (no auth, used by the load balancer)
---

| Endpoint | Response |
|---|---|
| `GET /q/health/live` | `200` if the JVM is up |
| `GET /q/health/ready` | `200` only if PostgreSQL and Redis are reachable — else `503` |


### Moderation Service (port 8084)
---

Source: [7 - Application Classes.md § 5. Moderation Service](7%20-%20Application%20Classes.md) — **MVP note applies**: only the sync-check endpoints below are real MVP surface; everything else in [3 - System Design.md § Moderation Service Details](3%20-%20System%20Design.md) (ML toxicity, image classification, `/moderation/analytics`) is Phase 2, not built now.

#### Sync Content Checks (MVP)
---

Internal-only — called server-to-server by Core API before storing a review/message/reply, never exposed through the public load balancer. Auth is network-level (internal VPC / service mesh trust), not an end-user JWT.

| Endpoint | Auth | Request | Response | Errors |
|---|---|---|---|---|
| `POST /moderation/check-text` | internal (Core API only) | `ModerationCheckRequest {text, type, user_id}` | `200 ModerationCheckResultResponse {approved, checks_passed[], score}` (<200ms) | `VALIDATION_ERROR` |
| `POST /moderation/check-url` | internal (Core API only) | `{url}` | `200 ModerationCheckResultResponse` | `VALIDATION_ERROR` |

#### Health (no auth, used by the load balancer)
---

| Endpoint | Response |
|---|---|
| `GET /q/health/live` | `200` if the JVM is up |
| `GET /q/health/ready` | `200` |


## Error Catalog
---

Every error code the API can return, with HTTP status, user-facing message, and trigger condition — collected from scattered mentions across [2 - Requirements.md](2%20-%20Requirements.md) and [4 - Business logic.md](4%20-%20Business%20logic.md). Codes not already fixed in those files were named here for the first time, following the existing `SCREAMING_SNAKE_CASE` style (`EMAIL_NOT_VERIFIED`, `ORDER_CLOSED`, etc.).

### Error Body (RFC 9457)
---

Every error response is a problem of [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) (`Content-Type: application/problem+json`), regardless of service:

```json
{
  "type": "urn:profinder:problem:order-closed",
  "title": "Order closed",
  "status": 409,
  "detail": "This order is closed",
  "instance": "/api/v1/orders/4f1c.../responses",
  "code": "ORDER_CLOSED"
}
```

- `type` — a URN that names the code: `urn:profinder:problem:` + the code in lower case with `-` (`ORDER_CLOSED` → `order-closed`).
- `title` — a short name of the kind of error, the same for every error of the code.
- `status` — the HTTP status (the same as the status of the response).
- `detail` — human-readable, safe to show in a UI as-is (the "Message" column below is its default).
- `instance` — the path of the request.
- `code` — extension member: one of the values below, stable, machine-matchable. Match on `code`, not on `title` or `detail`.
- `violations` — extension member of a failed field check (`VALIDATION_ERROR` from Bean Validation): a list of `{"field", "in", "message"}`, one per invalid field (see [Generic / Cross-Cutting](#generic--cross-cutting)). Absent in other errors.
- The body is made by the `quarkus-resteasy-problem` library; the application adds the `code` and the `type` (`ErrorCode`, `ErrorCodeProcessor`) and the error classes that carry their own code (`ApiException`).
- A body that cannot be read (not valid JSON, a value of the wrong type) has the `detail` "The request body is malformed"; the text of the parser is never shown. The `401` of a missing token has the same body and the code `UNAUTHENTICATED`.


### Generic / Cross-Cutting
---

Apply to every service, not tied to one domain.

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `VALIDATION_ERROR` | 400 | "Some fields are invalid" | request body fails Jakarta Bean Validation; `violations` lists the invalid fields. Also used, with the reason in `detail` and no `violations`, for a request that breaks a business rule (the two passwords differ, the old password is wrong, a chat with yourself) and for a body that cannot be read (not valid JSON, or a value of the wrong type or format such as a date that is not ISO 8601) |
| `UNAUTHENTICATED` | 401 | "Please log in" | missing/invalid/expired JWT |
| `FORBIDDEN` | 403 | "You don't have permission to do this" | valid token, wrong role/ownership for the action |
| `NOT_FOUND` | 404 | "Not found" | resource id doesn't exist (or is soft-deleted and treated as gone) |
| `CONFLICT` | 409 | "This item was modified, please refresh" | optimistic-locking failure (`version` mismatch) — see [4 - Business logic.md § Concurrency & Edge Cases](4%20-%20Business%20logic.md#concurrency--edge-cases). Also the answer, with the reason in `detail`, to a request that does not fit the current state of the resource: a status change that is not allowed (for example cancelling a completed order) or a second bid of the same professional on an order. The more specific codes (`ORDER_NOT_DRAFT`, ...) come with the order lifecycle in 2.6.0 |
| `RATE_LIMITED` | 429 | "Too many requests, try again later" | any per-IP/per-user/per-endpoint request limit from [NFR-Sec-7](2%20-%20Requirements.md) **except** the login lockout (that is `ACCOUNT_LOCKED`); response carries `Retry-After` |
| `INTERNAL_ERROR` | 500 | "Something went wrong, please try again" | unhandled server error |


### Auth Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `INVALID_CREDENTIALS` | 401 | "Incorrect email or password" | login with wrong password, or unknown email |
| `ACCOUNT_LOCKED` | 429 | "Too many failed attempts, try again in 15 minutes" | login lockout only: 5 failed logins in a sliding 15-min window ([FR-Auth-1](2%20-%20Requirements.md)); carries `Retry-After` |
| `EMAIL_NOT_VERIFIED` | 403 | "Please verify your email to do this" | `PENDING_VERIFICATION` account attempts publish/respond/message/review/appear-in-search ([4 - Business logic.md § Email Registration](4%20-%20Business%20logic.md#email-registration)) |
| `EMAIL_ALREADY_REGISTERED` | 409 | "An account with this email already exists" | registration with a duplicate (case-insensitive) email |
| `VERIFICATION_TOKEN_INVALID` | 400 | "This verification link is invalid or expired" | expired (>24h) or already-used verification token |
| `RESET_TOKEN_INVALID` | 400 | "The password reset code is invalid or expired" | wrong, expired or already-used password-reset code (a 6-digit code from the email; it becomes a 15-minute link in 2.2.0) |
| `RESEND_TOO_SOON` | 429 | "Please wait before requesting another email" | resend verification faster than 1/60s or beyond 5/hour |
| `IDENTITY_ALREADY_LINKED` | 409 | "This account is already linked to another user" | the provider identity belongs to another ProFinder account (one identity, one account) |
| `LAST_LOGIN_METHOD` | 400 | "Add another way to sign in before removing this one" | unlinking the only remaining way to sign in (no password and no other provider) |
| `PROVIDER_EMAIL_REQUIRED` | 400 | "The provider did not share a verified email" | the provider returned no email, or an unverified one |
| `ACCOUNT_NOT_FOUND` | 404 | "No account for this sign-in, please sign up first" | provider sign-in with no linked account and no role to create one with |
| `ROLE_IMMUTABLE` | 403 | "Role can't be changed — contact support" | attempt to change role via a non-support path ([FR-Auth-3](2%20-%20Requirements.md)) |
| `REFRESH_TOKEN_INVALID` | 401 | "Session expired, please log in again" | refresh token expired, revoked, or unknown |
| `REFRESH_TOKEN_REUSED` | 401 | "Session expired, please log in again" | a rotated (already-used) refresh token is presented again → whole family revoked ([4 - Business logic.md § Sessions & Tokens](4%20-%20Business%20logic.md#sessions--tokens)) |
| `SESSION_REVOKED` | 401 | "Session expired, please log in again" | Redis denylist hit (ban / suspension / password change / role change / logout-all) |


### Orders & Responses Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `ORDER_NOT_DRAFT` | 409 | "This order can no longer be edited this way" | attempting to hard-delete or re-publish a non-`DRAFT` order ([4 - Business logic.md § DRAFT](4%20-%20Business%20logic.md)) |
| `ORDER_CLOSED` | 409 | "This order is closed" | response (or edit) submitted to a `CLOSED` order ([FR-Responses-1](2%20-%20Requirements.md)), or `close` / `extend` called on an order that is already `CLOSED` |
| `ORDER_EXPIRED` | 409 | "This order has expired" | response submitted to an order past `expires_at` (customer must extend first) |
| `PROFILE_INCOMPLETE` | 403 | "Complete your profile to do this" | `INCOMPLETE` professional tries to respond/appear in search ([FR-Profile-P5](2%20-%20Requirements.md)) |


### Review Errors
---

No domain-specific codes beyond the generic ones — posting/editing a review is an upsert (one per pair), so there's no "duplicate review" error; replying to a `PROFESSIONAL`-direction review (customer reliability rating) is simply not exposed as an action at all, so it surfaces as `FORBIDDEN` if attempted.


### Profiles & Categories Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `CATEGORY_REQUIRED` | 400 | "You must keep at least one category" | professional tries to remove their last remaining category — replace-only rule ([5 - State Machines.md § Professional Profile](5%20-%20State%20Machines.md)) |
| `CITY_REQUIRED` | 400 | "You must keep at least one city" | professional tries to remove their last remaining city, same rule |


### Reports & Moderation Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `CANNOT_REPORT_SELF` | 400 | "You can't report yourself" | `reporter_id == reported_user_id` ([FR-Reports-1](2%20-%20Requirements.md)) |
| `DUPLICATE_REPORT` | 409 | "You already reported this user today" | second report on the same `(reporter, reported_user)` pair within 24h ([FR-Reports-12](2%20-%20Requirements.md)) |
| `MODERATION_TARGET_NOT_VERIFIED` | 409 | "This account hasn't verified its email yet — suspend/ban isn't available until it does" | moderator tries to suspend/ban a `PENDING_VERIFICATION` account ([5 - State Machines.md § Account Status](5%20-%20State%20Machines.md)) |
| `ACCOUNT_SUSPENDED` | 403 | "Your account is suspended until {date}" | a suspended user attempts any restricted action |
| `ACCOUNT_BANNED` | 403 | "Your account is banned" | a banned user attempts any action except logout / file one appeal |
| `APPEAL_WINDOW_EXPIRED` | 400 | "The 30-day appeal window has passed" | ban appeal filed after `ban_appeal_window_days` ([FR-Reports-13](2%20-%20Requirements.md)) |
| `APPEAL_ALREADY_EXISTS` | 409 | "You've already appealed this ban" | one appeal per ban, second attempt rejected |
| `SAME_MODERATOR_REVIEW` | 403 | "A different moderator must review this appeal" | the banning moderator tries to review their own appeal ([4 - Business logic.md § Ban Appeals](4%20-%20Business%20logic.md#ban-appeals)) |


### Account Deletion Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `ACCOUNT_DELETION_BLOCKED` | 409 | "Can't delete your account while a ban/suspension or open report is active" | self-delete attempted under an active ban/suspension or with an open report ([4 - Business logic.md § Account Deletion](4%20-%20Business%20logic.md#account-deletion)) |


### Search Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `SEARCH_UNAVAILABLE` | 503 | "Search is temporarily unavailable" | Elasticsearch is down, no PostgreSQL fallback ([4 - Business logic.md § Search Failure Handling](4%20-%20Business%20logic.md#search-failure-handling)) |


### File Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `FILE_TOO_LARGE` | 413 | "File exceeds the size limit" | upload exceeds the per-type limit ([4 - Business logic.md § File Storage](4%20-%20Business%20logic.md#file-storage)) |
| `INVALID_FILE_TYPE` | 415 | "This file type isn't allowed here" | magic-byte check fails (wrong type for the upload purpose, or an executable in a message attachment) |
| `STORAGE_UNAVAILABLE` | 503 | "Upload failed, please try again" | MinIO is down — upload fails immediately, no queueing ([4 - Business logic.md § System-Failure Behaviour](4%20-%20Business%20logic.md#system-failure-behaviour)) |


### Messaging Errors
---

| Code | HTTP | Message | Trigger |
|---|---|---|---|
| `USER_BLOCKED` | 403 | "You can't message this user" | sender is blocked by (or has blocked) the recipient — history stays visible, only new messages are prevented ([4 - Business logic.md § Blocking](4%20-%20Business%20logic.md#blocking)) |


### Internal / Infrastructure Failures
---

Not client-facing error *codes* — these describe what happens when a piece of infrastructure itself is down, already specified in [4 - Business logic.md § System-Failure Behaviour](4%20-%20Business%20logic.md#system-failure-behaviour):

| Failure | Behaviour | Surfaces to client as |
|---|---|---|
| RabbitMQ down | Events queue in the outbox, flush on recovery | nothing — business operation still succeeds |
| Elasticsearch down | `503`, no PostgreSQL fallback; reindex events wait in the queue | `SEARCH_UNAVAILABLE` |
| Email (SMTP) down | Notification Service NACKs → RabbitMQ redelivers, 3 retries → `notifications.deadletter` | nothing — in-app notification still succeeds |
| MinIO down | Upload fails immediately, no queueing | `STORAGE_UNAVAILABLE` |

Any other unhandled server exception (a bug, an unexpected null, a driver timeout) is not individually cataloged — it's mapped by `ApiExceptionMapper` (see [7 - Application Classes.md § Shared / Cross-Service Classes](7%20-%20Application%20Classes.md)) to the generic `INTERNAL_ERROR` (500) response, with the real exception logged with a stack trace at `ERROR` level (structured JSON, per [NFR-Mon-6](2%20-%20Requirements.md)). A design-time catalog of internal exception types isn't useful here — that's an implementation detail, not a decision that needs documenting up front.


## Changelog
---

| Version | Date | Change |
|---|---|---|
| 1.22 | 2026-12-07 | **Login carries the role:** `LoginRequest {email, password, role}` as the code does. **Open question** added under Reviews: one review per customer and professional, or one per order. |
| 1.21 | 2026-11-06 | **`PATCH` semantics:** `null` is the same as not sent; `""` clears an optional text field (phone, description); first name, last name and the categories are required and can only be replaced (`CATEGORY_REQUIRED` for an empty list). |
| 1.20 | 2026-11-06 | **Error body checked on the running app:** the `401` of a missing token has the problem body with `UNAUTHENTICATED` (the "no body" limitation is gone); the title and the `detail` of a built-in error come from the code (no `HTTP 404 Not Found`); an unreadable body has the `detail` "The request body is malformed". |
| 1.19 | 2026-11-06 | **Error body is RFC 9457:** `application/problem+json` with `type`, `title`, `status`, `detail`, `instance` and the extension member `code`; a failed field check lists `violations` (`field`, `in`, `message`) instead of the `details` map; the `{"error": {...}}` envelope is gone. |
| 1.18 | 2026-11-04 | **Sync with the code (1.5.0):** `CONFLICT` also answers a status change that is not allowed and a second bid; `VALIDATION_ERROR` also answers a broken business rule (`details: null`) and a body that cannot be read; the reset error is about the 6-digit code until 2.2.0; `version` on `PATCH /customers/me` and `/professionals/me`; a text field is cleared with `null` or `""`; profile DTOs are `CustomerUpdateRequest`, `ProfessionalUpdateRequest`, `CustomerResponse`, `ProfessionalResponse`; `401`/`403` from Quarkus Security have no error body yet. |
| 1.17 | 2026-11-04 | **`PATCH` semantics:** a field that is not sent keeps its value, an optional text field sent as `null` or as an empty text is cleared (code: `Optional` fields read by `ClearableTextDeserializer`), a required field cannot be cleared. |
| 1.16 | 2026-11-04 | **Naming:** `/orders/{id}/responses` → `/orders/{id}/bids` (and `/bids/{id}`), the DTOs are named by direction (`BidCreateRequest`, `BidResponse`, `OrderResponse`, `LoginRequest`, ...) instead of `*Dto`, to match the code. |
| 1.15 | 2026-10-31 | **Account vs profile (D-1.5):** profile endpoints are per role (`GET/PATCH /customers/me`, `GET/PATCH /professionals/me`) instead of `/users/me/profile`; provider sign-in is `GET /auth/{provider}/login\|link\|callback` with the role in the signed `state` (the account and its profile are created together), `DELETE /auth/identities/{provider}` replaces `unlink`; `POST /auth/role`, `temp_token` and `ROLE_SELECTION_REQUIRED` are removed; new codes `IDENTITY_ALREADY_LINKED`, `LAST_LOGIN_METHOD`, `PROVIDER_EMAIL_REQUIRED`, `ACCOUNT_NOT_FOUND`. |
| 1.14 | 2026-10-28 | **Identifiers:** UUID v4 from the built-in `GenerationType.UUID` instead of v7 (decision 3 in [16 - Refactoring Roadmap.md](16%20-%20Refactoring%20Roadmap.md)): no extra library or custom generator, and the index-locality gain of v7 is not needed at this size. |
| 1.13 | 2026-10-28 | **Chat and own-user paths:** `GET /chats/me`, `/chats/{id}/messages`; profile, portfolio, preferences, device tokens and account deletion are under `/users/me/...`. **Orders:** publish, close and extend are one `PATCH /orders/{id}` (`status`, `expires_at`); the order DTO is `OrderDto`, the response DTOs are `OrderResponseCreateRequestDto` and `OrderResponseDto`. `RegisterRequestDto` carries `role`. |
| 1.12 | 2026-10-27 | **D-1.3:** `ORDER_ALREADY_CLOSED` merged into `ORDER_CLOSED`; `ACCOUNT_LOCKED` (login lockout) and `RATE_LIMITED` (other limits) described as distinct; `OrderCreateRequestDto.location` → `city`; reviews `direction` is `CUSTOMER\|PROFESSIONAL`; appeal `outcome` and examples use `UPPER_SNAKE_CASE`. |
| 1.11 | 2026-10-27 | **D-1.2:** `RegisterRequestDto` now carries `display_name`. `POST /auth/role` takes the limited `temp_token` from the Google callback (not a full JWT) and returns full tokens. The Google callback creates the account with no role. |
| 1.10 | 2026-10-27 | `FILE_TOO_LARGE` is now `413` and `INVALID_FILE_TYPE` is `415` (they were `400`), so clients can tell a size error from a type error by the status code. |
| 1.9 | 2026-10-26 | Added `GET /customers/{id}`: a public customer view for any authenticated user, without contact data, and no customer list. |
| 1.8 | 2026-09-10 | Standardised to the shared doc format (metadata, separators, changelog). Added the **`DELETE /me`** account-deletion endpoint (used by files 10, 11, 13 but previously undocumented). `ACCOUNT_DELETION_BLOCKED` status **403 → 409** to match [10 - Sequence Diagrams.md § E2](10%20-%20Sequence%20Diagrams.md) and [13 - Validation Rules.md](13%20-%20Validation%20Rules.md). Wired `GOOGLE_ACCOUNT_ALREADY_LINKED` to the Google-callback endpoint. Removed the stale "Next" section (Event Catalog is done — [9 - Event Catalog.md](9%20-%20Event%20Catalog.md)). |
| 1.7 | 2026-09-07 | Added the **UUID v7** and **enums returned raw** conventions — closed the last two open "API conventions" items. |
| 1.6 | 2026-09-05 | Rebuilt so all 5 services sit correctly under `## Endpoints`, with `## Error Catalog` as its own sibling section. |
| 1.5 | 2026-09-05 | Notification Service + Moderation Service endpoints — API spec now complete for all 5 services. |
| 1.4 | 2026-09-05 | Messaging Service: WebSocket protocol/envelope, Redis Pub/Sub fan-out, REST history/fallback. |
| 1.3 | 2026-09-05 | Auth Service endpoints; `/api/v1` base path. |
| 1.2 | 2026-09-05 | Core API endpoints (Orders, Responses, Reviews, Profiles, Reports, Search, Files, Health). |
| 1.1 | 2026-09-05 | API conventions + full Error Catalog, written as Markdown (not raw OpenAPI YAML). |
| 1.0 | 2026-09-05 | Initial. |
