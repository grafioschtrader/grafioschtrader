# Web Push Notifications to Android, iOS and iPadOS

**Code baseline:** backend 0.40.7, highest Flyway script `V0_40_7__allocation_ranges.sql`.

A triggered alarm, and later any message of the internal messaging system, reaches the user's phone or tablet as a
system notification (lock screen, notification centre) through the standard Web Push protocol. The receiving client is
the existing PWA `gt-mobile`. No store app, no developer account at Apple or Google and no central relay service are
involved: every GT installation sends directly to the push service of the browser vendor.

## 1. Scope and platforms

| Platform | Client | Push service (endpoint host) | Installation to the home screen |
|---|---|---|---|
| iOS | `gt-mobile` added to the home screen from Safari | `*.push.apple.com` (today `web.push.apple.com`) | **required**, Safari tabs get no `PushManager` |
| iPadOS | as iOS | `*.push.apple.com` | **required** |
| Android, Chrome / Edge / Samsung Internet / Opera | `gt-mobile` in the browser or installed | `fcm.googleapis.com` | optional |
| Android, Firefox | `gt-mobile` in the browser or installed | `updates.push.services.mozilla.com` | optional |

The protocol is identical for all of them: RFC 8030 (delivery), RFC 8291 (payload encryption, `aes128gcm`) and
RFC 8292 (VAPID). The endpoint host is the only difference the server sees.

Minimum iOS/iPadOS version: 16.4 (Web Push for home screen web apps), and not below the oldest Safari the production
build of `gt-mobile` supports under the Angular 22 browser baseline. The supported version stated in the manual is the
one the release acceptance (§10) ran on.

Out of scope: native apps with APNs/FCM SDKs (stage 2 of `doc/Requirements/Mobile_APP/Mobile_App_Specification.md`),
push to the desktop frontend `frontend` (it has no service worker), silent/background pushes, app badges, push for
direct user-to-user and role messages.

### 1.1 Delivery

| Stage | Content |
|---|---|
| 1 | Library mechanism (keys, subscriptions, encryption, sending), push channel of the alarm delivery, `gt-mobile` client, push result column in the desktop alarm notification table |
| 2 | Push channel for the registered message types of `SendMailInternalExternalService`, push column in the forward settings, device list in the desktop user settings |

## 2. Availability

Push is available when all three hold. `GET /api/webpush/config` reports the first one that fails as `reason`:

| Condition | `reason` |
|---|---|
| global parameter `g.webpush.use` is not `0` | `DISABLED` |
| `PublicBaseUrl.parse(g.public.base.url)` yields scheme `https` and `isDnsName()` with a host other than `localhost` | `NO_PUBLIC_HTTPS_URL` |
| the VAPID key pair of §3.1 is readable | `KEY_UNAVAILABLE` |

The second rule is stricter than the passkey rule of `PasskeyRelyingParty`, which also accepts `http://localhost`:
`g.public.base.url` is the VAPID `sub` claim, and Apple rejects a subject that is missing, `localhost` or not
`https:`. Further preconditions of the installation:

- **A valid TLS certificate.** Service worker and Push API exist only in a secure context; iOS does not accept a
  self-signed certificate for an installed web app.
- **Outbound HTTPS (443)** from the backend to the hosts of `g.webpush.allowed.hosts` (§4.4).

`g.webpush.use` is a `globalparameters` row (`property_int`, `input_rule` `enum:0,1`, value `1`) with the constant
`GLOB_KEY_WEBPUSH_USE` and default `1` in `GlobalParamKeyBaseDefault`, beside `GLOB_KEY_GTNET_USE`; a missing row
means `1`. `0` stops all sending; subscriptions are kept.

## 3. Data model

The entities of §3.1 and §3.2 are library entities in `grafiosch-base/src/main/java/grafiosch/entities/`, because only
`grafiosch-server-base` uses them.

**Migrations.** One GT Flyway migration of the delivering version in
`backend/grafioschtrader-server/src/main/resources/db/migration/` carries every change of this section, idempotent
after the pattern of `V0_40_1__sign_in_methods.sql`; when the delivering version already has an unreleased migration,
the statements are appended to it. The library baseline gets no hand-written version
(`backend/grafiosch-test-integration/migration-baseline/README.md`: fix the generator, then regenerate). After the GT
migration ran on the developer database, `V0_10_0__init.sql` is regenerated with `backend/g.bat`
(`scripts/export-grafiosch-baseline.mjs`) in the same change. It takes the two tables over because their entities
live in `grafiosch-base`, the `mail_setting_forward` column, the `g.webpush.use` row and the library `entity_limit`
rows.

### 3.1 `web_push_vapid_key` — the instance key pair

| Column | Type | Content |
|---|---|---|
| `id_web_push_vapid_key` | `INT` PK | always `1` |
| `public_key` | `VARCHAR(100) NOT NULL` | uncompressed P-256 point `0x04 ‖ X ‖ Y`, 65 bytes, base64url without padding |
| `private_key` | `VARCHAR(512) NOT NULL` | 32-byte scalar `S`, base64url, encrypted with `ConnectorApiKey.stringEncryptor()` like `user_totp.secret` |
| `created_at` | `DATETIME NOT NULL` | UTC |

- The public point is built from `ECPublicKey.getW()`, each coordinate left-padded to 32 bytes. `getEncoded()`
  returns X.509/SPKI and is used neither for the column, nor for `k=` of §4.3, nor for the record header of §4.2.
- Generated on first need by `WebPushVapidKeyService` (`KeyPairGenerator.getInstance("EC")`, `secp256r1`) inside a
  transaction that inserts with `INSERT IGNORE` and re-reads, so two concurrent first sends end with one key.
- No REST endpoint returns the private key; `GET /api/webpush/config` serves the public key.
- **A decryption failure pauses push and keeps all data.** When `private_key` cannot be decrypted
  (`EncryptionOperationNotPossibleException`, a wrong `JASYPT_ENCRYPTOR_PASSWORD`), availability becomes
  `KEY_UNAVAILABLE`, the service logs one error per start, and neither the key nor any subscription is touched. Once
  the password is corrected, the same key works again.
- **Rotation is an explicit administrator action:** `DELETE /api/webpush/admin/vapidkey` (§7) deletes the key row and
  every row of `web_push_subscription` in one transaction and clears the JWT cache of §4.3. Each subscription is bound
  to the public key it was created with, so every device has to be activated again (§5.3 shows it as inactive). This
  is the way out when the Jasypt password is lost for good.
- Not exported and not user-writable: listed in `ExportDefinitionCoverageTest.OMITTED_TABLES` with the reason
  "instance key, regenerated on demand". No limit key.

### 3.2 `web_push_subscription` — one row per device and browser

| Column | Type | Content |
|---|---|---|
| `id_web_push_subscription` | `INT` PK auto increment | |
| `id_user` | `INT NOT NULL` FK `user` | owner |
| `endpoint` | `VARCHAR(1024) NOT NULL` | push service URL from `PushSubscription.endpoint` |
| `endpoint_hash` | `CHAR(64) NOT NULL` UNIQUE | hex SHA-256 of `endpoint`; the column itself is too long for a unique index in `utf8mb4` |
| `p256dh` | `VARCHAR(100) NOT NULL` | client public key, base64url |
| `auth` | `VARCHAR(30) NOT NULL` | client auth secret, 16 bytes, base64url |
| `device_name` | `VARCHAR(50) NOT NULL` | proposed by the client (§5.2), editable |
| `full_content` | `TINYINT(1) NOT NULL DEFAULT 0` | `0`: notifications on this device carry only the short text of §4.1; `1`: the full text |
| `created_at` | `DATETIME NOT NULL` | UTC |
| `last_seen_at` | `DATETIME NOT NULL` | last confirmation by the client (§5.3) |
| `last_success_at` | `DATETIME NULL` | last acceptance by the push service (`201`/`202`) |
| `last_failure_at` | `DATETIME NULL` | |
| `last_failure_status` | `SMALLINT NULL` | HTTP status of the last failure, `0` for a timeout or I/O error |
| `failure_count` | `SMALLINT NOT NULL DEFAULT 0` | consecutive failures, reset by a success; diagnosis only |

- Entity `WebPushSubscription extends UserBaseID`, with `@JsonIgnore` on `endpoint`, `p256dh` and `auth`. REST never
  returns the entity: the list is `WebPushDeviceDTO` (`id`, `deviceName`, `fullContent`, `platform` derived from the
  endpoint host as `APPLE`, `GOOGLE`, `MOZILLA`, `MICROSOFT` or `OTHER`, `createdAt`, `lastSeenAt`, `lastSuccessAt`,
  `failureCount`, `thisDevice`).
- A row disappears only through the user, account deletion, a password reset by mail, rotation, or the push service
  answering `404`/`410`. Transient failures never delete it: twenty `503` in a row are an outage of FCM or Apple, not a
  dead device.
- ExportDefinition in `ExportDeleteHelper.exportDefinitions`, next to `UserPasskey`:
  `new ExportDefinition(WebPushSubscription.TABNAME, TENANT_USER.ID_USER, null, ExportDefinition.DELETE_USE)`.
  Not exported: a subscription is bound to one browser installation and to the key of this instance.

**Limits.** In `LimitKeyBaseConfig`, after the pattern of `KEY_USER_PASSKEY`:

```java
public static final LimitKey KEY_WEB_PUSH_SUBSCRIPTION =
    LimitKey.max(WebPushSubscription.class.getSimpleName(), OwnerScope.CREATOR);
// in registerUserOwnedCaps():
LimitKeyRegistry.register(new LimitKeyRegistration(KEY_WEB_PUSH_SUBSCRIPTION, WebPushSubscription.class,
    LimitCounters.userCount(WebPushSubscription.class.getSimpleName(), "idUser"), 10, "min:1,max:20",
    "MAX_WEB_PUSH_SUBSCRIPTION", false));
```

- `checkedOnGenericCreate` is `false` because `WebPushResource` does not extend `UpdateCreate`. The maximum is enforced
  by `EntityLimitService.fitsWithinLimit` in the activation itself (§7), under the user lock.
- `MAX` default `10` with `owner_scope` 2, seeded with the same literal in the GT migration and in
  `src/test/resources/db/migration/test/V4__seed_entity_limits.sql`.
- `DAY_CUD` default `20`, seeded in the GT migration only. `V4` holds only `MAX` defaults so that the integration tests
  are not throttled by a daily budget.
- What uses the daily budget: an activation that creates a row or takes one over (`ADD`), renaming or switching
  `full_content` (`UPDATE`), deleting (`DELETE`). The confirmation of §5.3 and the test notification do not: the
  session of `gt-mobile` ends with every close, so sign-ins are frequent, and the test has its own bucket (§7).

**Credentials.** `CredentialChangeService.resetPassword` deletes all subscriptions of the user next to
`tokens.deleteByIdUser`: a reset by mail is the path of someone who lost control of the account, and a foreign device
must stop receiving. `invalidateSessions` does not delete them, because it also runs for an ordinary password change,
passkeys and TOTP, which keep the devices. Instead, the notice `SecurityNoticeService.credentialChanged` lists the
names of the user's registered devices, so a device someone else registered with the old password is noticed and can
be removed from the device list.

### 3.3 `mail_setting_forward.push_notification`

`ALTER TABLE mail_setting_forward ADD COLUMN IF NOT EXISTS push_notification TINYINT(1) NULL;`

`MailSettingForward.pushNotification` is a `Boolean` with `@PropertyAlwaysUpdatable`. **The effective push flag** of
a user and message type is the stored value when the row exists and the value is not null, otherwise `pushDefault` of
the type. Existing rows therefore keep the default after the upgrade. `DataHelper.updateEntityWithUpdatable` copies
the field on every save, and a client that does not send it writes null, which again means the default; the forward
settings dialog of stage 1 therefore cannot switch push off by accident.

`MailSendForwardDefaultBase.MailSendForwardDefaultConfig` gains three fields, set in every
`new MailSendForwardDefaultConfig(...)` of `MailSendForwardDefaultBase.initialize` and
`MailSendForwardDefault.initialize`:

- `pushPossible` — the type may be pushed;
- `pushDefault` — the effective flag when nothing is stored;
- `requiresChannel` — at least one channel must remain; `NO_MAIL` is then accepted only with the effective push flag
  true.

| Message type | `pushPossible` | `pushDefault` | `requiresChannel` |
|---|---|---|---|
| `USER_ALGO_ALARM_TRIGGERED` | true | **true** | true |
| `USER_ADMIN_ANNOUNCEMENT`, `USER_ADMIN_PERSONAL_TO_USER` | true | false | false |
| `USER_SECURITY_HELD_INACTIVE`, `USER_SECURITY_MISSING_DIV_INTEREST`, `USER_SECURITY_MISSING_CONNECTOR` | true | false | false |
| `MAIN_ADMIN_RELEASE_LOGOUT`, `MAIN_ADMIN_HOLD_TABLE_INCONSISTENT` | true | false | false |

Registering a device is the user's opt-in; the alarm default therefore delivers to every registered device without a
further setting. A flag that is true while the user has no subscription sends nothing. Message types without an entry
in the default maps (`USER_GENERAL_PURPOSE_USER_TO_USER`, `USER_RECEIVED_PROPOSED_CHANGE`,
`MAIN_ADMIN_HISTORY_PROVIDER_NOT_WORKING`) are never pushed.

For `USER_ALGO_ALARM_TRIGGERED` the possible target types become `standardTargetTypeSet` plus `NO_MAIL`, so "push
only" can be chosen. The library `MailSettingForwardJpaRepositoryImpl.saveOnlyAttributes` rejects, for any type with
`requiresChannel`, `NO_MAIL` combined with an effective push flag of false:
`DataViolationException("message.target.type", "mail.forward.no.channel", null)`.

### 3.4 `algo_message_alert` — push step of the durable delivery

| Column | Type | Content |
|---|---|---|
| `delivery_push` | `TINYINT(1) NULL` | snapshot of the effective push flag, set together with `delivery_channels` |
| `delivery_push_title` | `VARCHAR(120) NULL` | full title |
| `delivery_push_body` | `VARCHAR(400) NULL` | full text |
| `delivery_push_short` | `VARCHAR(120) NULL` | short text for devices without `full_content` |
| `push_progress` | `JSON NULL` | `{"pending":[id,…],"accepted":[id,…],"dropped":[id,…]}`, subscription ids |
| `push_outcome` | `VARCHAR(16) NULL` | `ACCEPTED`, `PARTIAL`, `REJECTED`, `NO_DEVICE`, `DISABLED`, `EXPIRED` |
| `push_completed_at` | `DATETIME NULL` | push step finished (§6.1) |

An alarm whose recipient was resolved before the upgrade has `delivery_push` null. It is not pushed and finishes on the
channels it was resolved with.

## 4. Sending (`grafiosch-server-base`, package `grafiosch.webpush`)

### 4.1 Message and payload

```java
record WebPushMessage(String title, String body, String shortTitle, String shortBody, String url, Urgency urgency,
    String topic, Duration ttl) {}
```

Each device receives the full pair (`title`, `body`) when its `full_content` is set, otherwise the short pair. The
payload is the format the Angular service worker `ngsw-worker.js` displays without own code:

```json
{ "notification": {
    "title": "<title>", "body": "<body>",
    "icon": "assets/icons/icon-192.png", "tag": "<topic>",
    "data": { "onActionClick": { "default": { "operation": "navigateLastFocusedOrOpen", "url": "#/tabs/dashboard" } } } } }
```

- The click URL is relative: `ngsw-worker.js` resolves it with `new URL(url, registration.scope)`, so one message
  serves every device, whatever path `gt-mobile` is installed under.
- Every push carries a `notification`. iOS and Chrome demand `userVisibleOnly`, and Apple revokes a subscription that
  receives pushes without a visible notification. The declarative Apple format (`web_push: 8030`) is not sent in
  addition.
- `tag` is the topic. With no topic, `tag` is omitted.

**Lengths.** A title is cut to 120 characters, a body to 300 characters. The cut is made at the last space within the
final 40 characters of the limit; without one it cuts hard. `…` is appended in both cases. Cuts work on code points,
never inside a surrogate pair. The serialised JSON is then measured in UTF-8 bytes. Above 3 000 bytes the body is
shortened by further code points until it fits, which covers JSON escaping of quotes and line breaks and multi-byte
characters.

### 4.2 Encryption — RFC 8291 `aes128gcm`, JDK only

Inputs: `ua_public` = decoded `p256dh` (65 bytes), `auth_secret` = decoded `auth` (16 bytes), plaintext `P`.

```
(as_private, as_public) = new ephemeral P-256 key pair per message, as_public uncompressed (65 bytes)
ecdh_secret = KeyAgreement("ECDH").generateSecret()                // the X coordinate, 32 bytes
PRK_key     = HMAC-SHA256(auth_secret, ecdh_secret)
key_info    = "WebPush: info" ‖ 0x00 ‖ ua_public ‖ as_public
IKM         = HMAC-SHA256(PRK_key, key_info ‖ 0x01)                 // HKDF-Expand, L = 32
salt        = 16 random bytes                                      // SecureRandom
PRK         = HMAC-SHA256(salt, IKM)
CEK         = HMAC-SHA256(PRK, "Content-Encoding: aes128gcm" ‖ 0x00 ‖ 0x01)[0..16)
NONCE       = HMAC-SHA256(PRK, "Content-Encoding: nonce"     ‖ 0x00 ‖ 0x01)[0..12)
C           = AES-128-GCM(CEK, NONCE, P ‖ 0x02)                     // single record, 0x02 = last record
body        = salt(16) ‖ rs = 4096 (uint32 BE) ‖ idlen = 65 (1) ‖ as_public(65) ‖ C
```

`generateSecret()` is called without an algorithm name; `generateSecret("AES")` returns a different format. `rs`
stays 4096 and is not shortened to the plaintext length. `WebPushCrypto` takes the ephemeral key pair and the salt as
parameters of a package-private method, so the test of RFC 8291 Appendix A reproduces the published body byte for
byte.

### 4.3 VAPID — RFC 8292

- JWT ES256 signed with the private key of §3.1 through Nimbus `ECDSASigner`, which produces the JOSE signature
  `R ‖ S` (not DER). `nimbus-jose-jwt` is on the classpath through `spring-boot-starter-oauth2-resource-server` of
  `grafiosch-server-base`; no new dependency.
- Claims: `aud` = scheme + host (+ port if not 443) of the endpoint, `exp` = now + 12 h, `sub` = `g.public.base.url`.
- Header `Authorization: vapid t=<jwt>, k=<public_key>`.
- A JWT is cached under the pair (public key, `aud`) and reused until 1 h before `exp`. The rotation of §3.1 clears
  the cache, and the key in the cache entry makes a stale token impossible even without the clear.

### 4.4 HTTP request and the endpoint allow-list

- One shared `java.net.http.HttpClient`: connect timeout 5 s, request timeout 10 s, `Redirect.NEVER`, protocol left at
  the default (HTTP/2 negotiated, HTTP/1.1 as fallback). It is never forced to `HTTP_1_1`, because Apple's push
  service requires HTTP/2.
- `POST <endpoint>` with `Content-Encoding: aes128gcm`, `Content-Type: application/octet-stream`, `TTL` (seconds),
  `Urgency` (`high` or `normal`) and `Topic` when the message has one (at most 32 characters of the base64url
  alphabet).

**Allow-list, checked when a subscription is stored and again before every send.** The endpoint must have scheme
`https`, no user info, and a port that is absent or 443. Its host is normalised before the comparison: lower-cased,
converted with `IDN.toASCII`, trailing dot removed. A host that is an IPv4 or IPv6 literal is refused. An entry
`host` matches that host only; an entry `*.domain` matches every host ending in `.domain`, on a dot boundary. Property
`g.webpush.allowed.hosts`, default
`*.push.apple.com,fcm.googleapis.com,updates.push.services.mozilla.com,*.notify.windows.com`, read through an
`@Value` fallback so an application can override it in its own `application.properties`. This keeps a user from
making the server POST to an internal address.

Outcome mapping:

| Response | Outcome | Effect on the subscription |
|---|---|---|
| `201`, `202` | `ACCEPTED` | `last_success_at = now`, `failure_count = 0` |
| `404`, `410` | `GONE` | row deleted |
| `3xx`, `400`, `401`, `403`, `413`, any other unlisted status | `REJECTED` | `last_failure_at`, `last_failure_status`, `failure_count + 1`; error log |
| `429`, `5xx`, timeout, I/O error | `TRANSIENT` | `last_failure_at`, `last_failure_status`, `failure_count + 1`; a `Retry-After` header is returned to the caller |

A response updates or deletes only the subscription id the request was started for, and only while that row's
`endpoint_hash` is unchanged, so a late `410` cannot remove a row that was taken over in the meantime.

**Logging.** Never logged: endpoint (a capability URL), `p256dh`, `auth`, the JWT, the payload, the unfiltered
response body. Logged: subscription id, platform, status, and the `reason` field of a JSON error body of Apple or
FCM, cut to 100 characters.

### 4.5 `WebPushService` — one message to the devices of a user

```java
WebPushResult sendToUser(Integer idUser, WebPushMessage message, Set<Integer> onlySubscriptionIds);
record WebPushResult(Map<Integer, WebPushOutcome> outcomes, Duration retryAfter) {}
```

Returns an empty result without any request when push is unavailable (§2). Devices are sent to sequentially through
the interface `WebPushTransport`, whose production implementation is the HTTP client of §4.4. With the `MAX` limit
capped at 20 by its `input_rule` and the request timeout at 10 s, one alarm needs at most 200 s, inside the 5-minute
lease that `AlgoAlarmDeliveryService.claim` takes.

## 5. Client `gt-mobile`

### 5.1 Notification page

New route `settings/notifications` (`page/notification-settings.page.ts`) with `mobileAuthGuard`, placed before the
`**` entry, as a page of its own outside `tabs` with a back button. A bell button in the toolbar of the dashboard page
opens it; the icon is registered with `addIcons` like `logOutOutline`. The page shows the first matching state:

| Condition | Display |
|---|---|
| `GET /api/webpush/config` → `available: false` | text naming the reason (`DISABLED`, `NO_PUBLIC_HTTPS_URL`, `KEY_UNAVAILABLE`) |
| iOS/iPadOS and not standalone (`navigator.standalone !== true` and not `matchMedia('(display-mode: standalone)')`) | instruction "Share → Add to Home Screen", then open GT from the icon |
| `!('PushManager' in window)` or `!('Notification' in window)` | "This browser does not support notifications" |
| `navigator.serviceWorker.ready` not yet resolved, or the public key not yet loaded | short waiting state |
| `Notification.permission === 'denied'` | how to allow notifications again: iOS Settings → Notifications → GT; Android site settings of the browser |
| permission granted, subscription created, registration at the backend failed | button **Complete registration**, repeating the `POST` of §5.2 |
| this browser is registered (§5.3 answered `OWN`) | device name (editable), switch **Show the full text on this device** with an example of a full and a short alarm, button **Send test notification**, button **Disable notifications** |
| otherwise | button **Enable notifications** |

`SwPush.isEnabled` is true as soon as `navigator.serviceWorker` exists, before a worker is registered, and does not
replace the `ready` check. iPadOS reports a desktop user agent; it is recognised as
`/Macintosh/.test(navigator.userAgent) && navigator.maxTouchPoints > 1`.

Below, the list of all devices of the user (`GET /api/webpush/subscription`) with platform, name, the time of the
last acceptance labelled "accepted by the push service", and a delete action, so a lost phone can be removed from
another device.

### 5.2 Enabling and disabling

The **Enable** button becomes usable only when `navigator.serviceWorker.ready` has resolved and the public key is
loaded. Its handler calls `SwPush.requestSubscription({ serverPublicKey })` without any preceding `await`: iOS grants
the permission prompt only inside a user gesture. A local subscription left over from another account or an old key
was already removed when the page opened (`SwPush.unsubscribe()` needs no gesture). The resulting
`PushSubscription.toJSON()` is posted with `deviceName` to `POST /api/webpush/subscription`. `deviceName` is proposed
as platform and browser, e.g. `iPhone · Safari`, `iPad · Safari`, `Android · Chrome`, `Android · Firefox`; the user can
change it. A newly activated device starts with `full_content = 0`.

**Disable** computes the endpoint hash (`crypto.subtle.digest('SHA-256', …)`, hex) first, then calls
`DELETE /api/webpush/subscription/this`, then `SwPush.unsubscribe()`. The two results are shown separately: when the
server call fails, the local subscription is still removed and the device stays in the list for deletion from there.
Revocation on the server does not need a push-capable browser: the device list in `gt-mobile` (and in the desktop
from stage 2) deletes any device of the user.

### 5.3 Confirmation after sign-in

After a successful sign-in, `LoginPage.completeSignIn` (used by password, TOTP and passkey sign-in) navigates to the
dashboard first. Then, without delaying the navigation and ignoring every failure, it runs the confirmation, if
`SwPush.isEnabled`:

1. `SwPush.subscription.pipe(take(1), timeout(10 s))`. Without a subscription nothing else happens.
2. `POST /api/webpush/subscription/confirm` with the endpoint hash. The answer is `{ state }`:
   - `OWN` — the row belongs to the user; the server refreshes `last_seen_at` and keeps name and `full_content`;
   - `UNKNOWN` — no row has this hash (the user deleted the device, a password reset or a rotation removed it);
   - `OTHER_USER` — the row belongs to another user of this browser.
3. On `UNKNOWN` and `OTHER_USER` the client calls `SwPush.unsubscribe()` and shows a dashboard banner "Notifications
   are not active on this device", leading to §5.1.

The confirmation never creates or takes over a row: a device removed from the list stays removed until the user
activates it again on that device. When user B signs in on a browser that user A had registered, A's registration on
this browser ends (A's row receives `410` at the next send and disappears), and B receives nothing until B activates
the device. A session of A still open in a second tab cannot restore the row, because only the explicit activation
creates one.

Signing out and closing the app keep the subscription: the token lives in `sessionStorage`, so a session ends with
every close, but notifications must keep arriving.

### 5.4 Tap on a notification

`ngsw-worker.js` handles `onActionClick.default` and focuses or opens `#/tabs/dashboard` under the registration scope.
Without a session `mobileAuthGuard` sends the user to the sign-in page, which ends on `MOBILE_HOME`, the same dashboard
with its algo monitoring widget. `gt-mobile` has no tenant switch: the dashboard is that of the tenant signed in, which
for an advisor receiving the alarm of a managed tenant (`AlgoAlarmDeliveryService.recipient`) is not the alarm's
tenant.

`src/gt-mobile/ngsw-config.json` needs no change: push and notification click handling are part of `ngsw-worker.js`.
The worker runs only in the production build (`enabled: !isDevMode()`), so the feature is tested with
`npm run buildprod:mobile` behind HTTPS, not with `npm run start:mobile`.

## 6. Delivery paths

### 6.1 Alarms — `AlgoAlarmDeliveryService` (stage 1)

**Snapshot.** `authorizedClaim`, where it resolves `channels` today, also resolves the effective push flag of
`USER_ALGO_ALARM_TRIGGERED` (§3.3) and fills:

- `delivery_push`;
- `delivery_push_title` — the subject `algo.alarm.subject`, cut by §4.1;
- `delivery_push_body` — `AlgoAlarmTextRenderer.describe(...)`, cut by §4.1. Not `body(...)`, which prefixes
  `algo.alarm.mail.body.prefix` and would push the instrument name off the lock screen;
- `delivery_push_short` — the application key `algo.alarm.push.short` ("New alarm: {0}") with the context name, and
  the short title `Grafioschtrader`.

`NO_MAIL` with an effective push flag of false sets `delivery_status = CANCELLED` with `delivery_error` "No
notification channel selected" instead of entering the retry schedule; the forward setting refuses this combination
on save (§3.3).

**Channel predicates.** `null` keeps its meaning "not yet resolved":

```java
needsInternal(a) = a.getDeliveryChannels() == null
    || INTERNAL_MAIL.name().equals(a.getDeliveryChannels()) || INTERNAL_AND_EXTERNAL_MAIL.name().equals(a.getDeliveryChannels())
needsExternal(a) = EXTERNAL_MAIL.name().equals(a.getDeliveryChannels())
    || INTERNAL_AND_EXTERNAL_MAIL.name().equals(a.getDeliveryChannels())
needsPush(a)     = Boolean.TRUE.equals(a.getDeliveryPush())
```

**One pass tries every open channel.** `deliverPending` runs, per alarm and after the authorized claim, the open
channels in the order internal → push → external. Each step commits its own completion in a transaction right after
it succeeds and before the next step starts (`internal_completed_at`; `push_progress`, `push_outcome`,
`push_completed_at`; `external_completed_at`). A failing step is remembered and the following steps still run, so a
push outage does not hold back the e-mail. The recipient, permission and lease check of `authorizedClaim` runs before
every external step, as today before SMTP. After the pass: no failure → `DELIVERED`; otherwise the existing `failed`
path with the retry schedule of `retryMinutes`, whose `next_attempt_at` is moved to the push service's `Retry-After`
when that is later. Completed steps are never repeated.

**Push step.**

1. `remaining = alert_time + 24 h − now`, both UTC (`getAlertTime()` and the service clock). `remaining < 1 s` →
   `push_outcome = EXPIRED`, step complete, no request. A notification that late misleads more than it helps; the
   internal message and the e-mail remain.
2. First attempt: `pending` = all subscription ids of the recipient. No subscription → `NO_DEVICE`, complete. Push
   unavailable → `DISABLED`, complete.
3. `WebPushService.sendToUser(recipient, message, pending)` with `TTL = floor(remaining)` seconds, `Urgency.HIGH`,
   topic and tag `"a" + id_algo_message_alert`. `ACCEPTED` moves an id to `accepted`, `GONE` and `REJECTED` to
   `dropped`, a vanished row is dropped, `TRANSIENT` keeps it in `pending`.
4. `pending` empty → complete with `ACCEPTED` (all accepted), `PARTIAL` (some accepted), `REJECTED` (none accepted).
   `pending` not empty → the step failed and the next attempt sends only to the ids still pending.

The topic is unique per alarm: a retry replaces at the push service only an undelivered copy of the same alarm, and two
alarms of one strategy, for different instruments or directions, never replace each other. A device that accepted is
not addressed again for that alarm. A device can still show an alarm twice when the push service accepted but the
response was lost (a timeout counts as `TRANSIENT`), or when the process ended between the acceptance and the commit of
`push_progress`.

**Push only.** With `NO_MAIL` and push, no internal message is written; the row in the alarm notification table is the
record. When such an alarm ends with `push_outcome` other than `ACCEPTED` or `PARTIAL`, `delivery_status` becomes
`FAILED` with the outcome as `delivery_error`, so the table shows it. `retry` resets the push step (`push_progress`,
`push_outcome`, `push_completed_at`) when the outcome was `NO_DEVICE`, `DISABLED` or `REJECTED`, so a device
registered afterwards receives it.

**Desktop.** `frontend/src/app/algo/component/algo-alert-notification-table.component.ts` gets a column for
`pushOutcome`, translated through the enum keys `ACCEPTED`, `PARTIAL`, `REJECTED`, `NO_DEVICE`, `DISABLED`,
`EXPIRED`; the interface `AlertNotification` in `algo-alert.service.ts` gains the field.

### 6.2 Other messages — `SendMailInternalExternalService` (stage 2)

The private `sendMailInternAndOrExternal(...)` today resolves the redirect target and the localised subject inside
`if (msgTargetType != MessageTargetType.NO_MAIL)`. Both move before the channel branches, so a push-only setting
works:

- the effective push flag is read from the setting row of the **addressed** user, the same row whose
  `message_target_type` governs the mail channels;
- the devices are those of the **resolved** recipient after `id_user_redirect`; the addressed user receives no push
  when the message is redirected.

The push is sent through a separate bean method annotated `@Async` (`WebPushAsyncSender.send`), like
`MailExternalService.sendSimpleMessageAsync`; a failure is logged and never fails the message. HTML tags are removed
from the text before the cut of §4.1. Full pair: subject and text. Short pair: `Grafioschtrader` and the library key
`g.push.new.message` ("New message in Grafioschtrader"), because message texts can be private. `Urgency.NORMAL`, no
topic, TTL 24 h, no retry.

**Announcements to every user.** `sendFromRESTApiMultiOrSingle` routes a message to `ROLE_EVERY_USER` through
`sendExternalAdminMessageToEveryUser` and `sendInternalAdminMessageToEveryUser`, outside the method above. Push for
`USER_ADMIN_ANNOUNCEMENT` therefore gets its own step there: one query selects the enabled users whose effective push
flag for this type is true and who have at least one subscription, each user once, regardless of the number of roles;
each receives one push.

## 7. REST — `WebPushResource` (`grafiosch-server-base`, `/api/webpush`)

All paths lie under `/api/**`, which `SecurityConfig` restricts to `USER` or `LIMIT_EDIT`; none is `permitAll`.

| Method and path | Purpose |
|---|---|
| `GET /config` | `{ available, reason, publicKey }` (§2) |
| `GET /subscription` | own devices as `WebPushDeviceDTO`; the header `X-Push-Endpoint-Hash` marks `thisDevice` |
| `POST /subscription` | explicit activation `{ endpoint, keys: { p256dh, auth }, deviceName }` |
| `POST /subscription/confirm` | `{ endpointHash }` → `{ state: OWN \| UNKNOWN \| OTHER_USER }` (§5.3); Bucket4j bucket of 30 per hour per user |
| `PUT /subscription/{id}` | `{ deviceName, fullContent }` |
| `DELETE /subscription/{id}` | delete |
| `DELETE /subscription/this` | deletes the row named by `X-Push-Endpoint-Hash` when it belongs to the caller |
| `POST /subscription/{id}/test` | test notification to that device, full pair; Bucket4j bucket of 5 per 10 minutes per user; answers the outcome, worded as "accepted by the push service", never "delivered" |
| `DELETE /admin/vapidkey` | rotation of §3.1; `ROLE_ADMIN` |

**Activation.** In one transaction, after the pattern of `CredentialChangeService.addPasskey`: lock the user
(`lockFresh`), `DailyLimitService.check`, find the row by `endpoint_hash`:

- the caller's own row → keys and name refreshed, no budget used;
- no row → `EntityLimitService.fitsWithinLimit(user, KEY_WEB_PUSH_SUBSCRIPTION, null, 1)`, insert;
- another user's row (the same browser, another account) → the same limit check for the caller including the taken
  row; at the limit the activation is refused and the other user's row stays unchanged, otherwise the row moves to the
  caller with the new keys, `full_content = 0`.

Then `DailyLimitService.log`. Because the user row is locked, two parallel activations at nine of ten devices yield
one more device, not two.

**Ownership.** `PUT`, `DELETE` and `test` load the row by id **and** caller; another user's id answers `404`. Rename,
`full_content` and delete call `DailyLimitService.check` and `.log` (§3.2).

**Validation** in `WebPushSubscriptionJpaRepositoryImpl.saveOnlyAttributes`: the allow-list of §4.4; `p256dh`
decodes to 65 bytes starting with `0x04` and lies on P-256; `auth` decodes to 16 bytes; `deviceName` 1–50
characters. Field keys `web.push.endpoint`, `web.push.keys`, `device.name`; message key `web.push.invalid`.

## 8. Texts

Library keys (`grafiosch-base/src/main/resources/i18n/messages*.properties`, English, German, French in one commit):
field labels and errors of §3 and §7, the three reasons of §2, `MAX_WEB_PUSH_SUBSCRIPTION`,
`mail.forward.no.channel`, `g.push.new.message`, the push column header of the forward settings (stage 2), the global
parameter `g.webpush.use`, the device names list in the credential notice, the test notification title and body.

Application keys (`grafioschtrader-common/src/main/resources/message/messages*.properties`, English and German): the
texts of the `gt-mobile` page §5.1 including the iOS installation instruction, the "permission denied" help and the
inactive banner, `algo.alarm.push.short`, the push outcome enum keys of §6.1 and their column header.

## 9. Desktop (stage 2)

- `frontend/src/app/lib/mail/component/mail.forward.setting.table.edit.component.ts`: column **Push**, editable when
  `pushPossible`, showing `pushDefault` for a null value and always sending an explicit value on save.
- User settings: a library component listing the devices of `GET /api/webpush/subscription` with rename, the
  `full_content` switch and delete, for removing a lost device without a phone at hand.

## 10. Tests

Following the testing rules of `CLAUDE.md`. The HTTP transport is replaced in tests by a recording
`WebPushTransport` that answers the status a case sets; it is a test implementation of the interface, not a Mockito
mock, and the endpoint rules stay the production rules.

**Unit tests (`grafiosch-server-base`)**

- `WebPushCryptoTest`: RFC 8291 Appendix A, the published body reproduced byte for byte from its keys, salt and
  plaintext, with `rs = 4096`.
- `VapidJwtTest`: the token verifies with the public key, `aud` is the endpoint origin, `exp - now ≤ 24 h`, `sub` is
  `g.public.base.url`; after a rotation no cached token of the old key is used.
- `WebPushEndpointPolicyTest`: accepts `web.push.apple.com`, `fcm.googleapis.com`,
  `updates.push.services.mozilla.com`, a `*.notify.windows.com` host, `WEB.PUSH.APPLE.COM.` (case and trailing dot);
  refuses `http:`, an IPv4 and an IPv6 literal, user info, port 8443, `web.push.apple.com.evil.example` and
  `x.fcm.googleapis.com` (subdomain of an exact entry).
- `WebPushPayloadTest`: the serialised payload stays within 3 000 bytes for a body with emoji, quotes, line breaks and
  one long word; the title cut rule with and without a space in the final 40 characters.
- `WebPushOutcomeTest`: `301`, `418` and `403` are `REJECTED` and keep the row; `410` deletes it; `503` with
  `Retry-After` is `TRANSIENT` and returns the delay; twenty `503` keep the row.

**Library REST (`grafiosch-test-integration`, its `ResourceTestSuite`)**, each test creating its own user and removing
its rows: activation, refreshing an own row without using the budget, takeover by a second user, takeover refused at
the limit with the original row unchanged, two parallel activations at nine of ten, `PUT`/`DELETE`/`test` on a foreign
id answer `404`, the three states of `confirm` and that it uses no budget, account deletion removes the rows, password
reset removes them and an ordinary password change keeps them.

**Key handling:** a start with a wrong Jasypt password reports `KEY_UNAVAILABLE` and leaves key and subscriptions
intact; with the right one the same public key is served; the rotation endpoint replaces the key and empties the
subscriptions.

**Alarm delivery (`grafioschtrader-server`, `AlgoAlarmDeliveryServiceTest`)** with the recording transport:

- a lasting push outage: the e-mail leaves in the first pass; after recovery only push is attempted again;
- one device `201`, another `503`: the retry addresses only the second;
- `TTL` equals the seconds remaining to `alert_time + 24 h`; an alarm older than 24 h completes as `EXPIRED` without a
  request;
- push only without a device ends `FAILED` with `NO_DEVICE`, and `retry` after an activation sends it;
- `NO_MAIL` with push off ends `CANCELLED` without a retry;
- an alarm resolved before the upgrade (`delivery_push` null) is not pushed;
- two alarms of one strategy for two instruments carry different topics;
- a user with an existing forward row from before the upgrade (`push_notification` null) receives the push.

**Real devices before release:** iPhone on the oldest supported iOS (installed), iPad (installed), Android with Chrome,
Android with Firefox. Per device:

- enable; test notification with the app closed, observed on the lock screen (an "accepted" answer alone does not
  count);
- short and full text;
- tap from a cold start and with the app open;
- an alarm triggered by an absolute price alert;
- removal from a second device, then reopening and signing in on the first: it stays inactive and a new alarm does not
  arrive;
- the same after a password reset;
- two accounts on one browser.

Browser permission prompts and push services are not reachable from the Playwright suite; no Playwright spec is
added.

## 11. Platform behaviour the manual must explain

- iOS and iPadOS: only from the home screen icon, from the supported version on. Notifications are configured per app
  under Settings → Notifications → GT; Focus modes and "Show Previews" apply. Removing the icon removes the
  subscription; the push service answers `410` afterwards and the row disappears.
- Android: works in the browser tab, installation optional. Battery optimisation of some manufacturers delays
  notifications; an exemption for the browser helps. Devices without Google Play services receive pushes only in
  Firefox. "Force stop" of the browser stops delivery until it is started again.
- Content: by default a notification says only that there is a new alarm and for which strategy; the full text with
  instrument and prices is a per-device choice. The payload is end-to-end encrypted between GT and the device. The push
  service still sees the endpoint, size, time, TTL, urgency and topic.
- Delivery is not guaranteed; "accepted by the push service" is not "shown on the device". The internal message and
  the e-mail remain the record, and with "push only" the alarm list.
- Signing out keeps notifications on the device. Another user signing in on the same browser ends them until someone
  activates them again. A device removed from the list stays removed; notifications already queued at the push service
  may still arrive.
- A tap opens the dashboard of the tenant signed in, which for an advisor may not be the tenant of the alarm.

## 12. Decisions

| Question | Decision |
|---|---|
| Client | the existing PWA `gt-mobile`; no store app |
| Library or application | sending, keys, subscriptions and REST in the library; `gt-mobile` is the GT client |
| Sending implementation | JDK crypto plus Nimbus already on the classpath; no web push library and no BouncyCastle |
| Where the private key lives | own table, encrypted with the Jasypt encryptor; not in `globalparameters`, whose `g.` rows `nv.bat` dumps into the test data and the library baseline and `GET /api/globalparameters` returns in full |
| Decryption failure of the key | pause push, keep key and subscriptions; rotation only by explicit administrator action |
| Push as part of `MessageTargetType` | no; an independent, nullable flag beside it, otherwise every channel doubles the enum's combinations and existing rows would switch push off |
| Opt-in | activating a device; push on by default for alarms only, for `MAIN_ADMIN_RELEASE_LOGOUT` as well off |
| Lock screen content | short text by default; full text switched on per device |
| Re-registration | only by explicit activation; sign-in merely confirms, so a removed device stays removed |
| Shared browser | another user's sign-in ends the previous user's registration on that browser |
| Channel independence | every open channel is tried in each pass; a push outage never delays internal message or e-mail |
| Partial push success | per-device progress on the alarm; a retry addresses only the devices still pending |
| Alarms older than 24 h | no push; TTL is the time remaining to 24 h after the alarm |
| Topic and tag | per alarm, so separate alarms never replace each other |
| Transient push failures | never delete a subscription; only `404`/`410`, the user, a reset or a rotation do |
| Endpoint hosts | allow-list with host normalisation, overridable by property, against server-side request forgery |
| Account recovery by mail | deletes all subscriptions; other credential changes keep them and the notice lists the devices |
| Notification target | relative `#/tabs/dashboard`; no alarm detail page and no tenant switch in `gt-mobile` |
| Library baseline | regenerated with `g.bat`; no hand-written library migration |
