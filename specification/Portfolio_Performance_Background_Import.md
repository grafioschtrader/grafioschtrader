# Background execution for Portfolio Performance imports

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

The 5,000-deposit dry run in Playwright spec 510 took 359 seconds on the local test database. The API routes
rendered by `util/installer/gt-install.sh` inherit the web server timeout. The nginx
[proxy read timeout](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_read_timeout) defaults to
60 seconds. Apache [ProxyTimeout](https://httpd.apache.org/docs/2.4/mod/mod_proxy.html#proxytimeout) inherits
[TimeOut](https://httpd.apache.org/docs/2.4/mod/core.html#timeout), whose upstream default is 60 seconds.
Check the effective virtual host configuration when deploying. Local overrides can differ.

## Request and result

Keep the synchronous endpoints available. The mapping view submits checks and imports to
`POST /ppimport/jobs` with the existing multipart parts and an explicit dry-run flag. Validate the authenticated
user, tenant, write access and upload size before admission. Return HTTP 202 and an opaque random identifier once
the job has been accepted. Reject a full queue with HTTP 429. Bound the queue by job count and total retained bytes.
Allow only one active job per tenant. Repeated submissions with the same client-generated request identifier for
the same owner must return the existing job and never create another portfolio.

Poll `GET /ppimport/jobs/{id}` for the state, completed and total operation counts, and the final
`PpImportReport`. Only the submitting user acting for the original tenant may read it. Check the owner on
every request. Use HTTP 404 for unknown or inaccessible jobs. Stop polling on terminal states. Enable import
only after a successful check of the same upload and mapping. A connection failure must resume polling the
existing job. Never automatically resubmit an import after a missing result.

## Execution and privacy

Decrypt and unpack inside the upload request with the limits of `PpFileReader`. Retain only the protobuf
payload of a PP file, or the JSON of a Ghostfolio file, in memory alongside the mapping, identity and job metadata. Never queue the password, multipart object,
original file or security context. Exclude payloads and booking details from logs and persistent task parameters.
Erase the byte buffer on completion, rejection, cancellation and shutdown. Expire reports and request identifiers
after a bounded retention period. Use a single process or route polling to the owning process.

Pass the user ID, the tenant ID and the zone of `ClientClock.zone()`, resolved at admission, explicitly; the worker
has no request header, and the zone decides the dates of a Ghostfolio file and belongs to its dry-run receipt. Load the current user and recheck permissions at worker start.
Bind a fresh authentication for code that reads `SecurityContextHolder`, including repository and limit checks.
Clear it in a finally block. Reuse the transaction boundaries of `PpImportService`, including the separate
currency-pair preparation and tenant lock. Publish success only after commit or successful dry-run rollback.
If the process ends before the client receives a result, display an indeterminate state and ask the user to
check existing portfolios before starting a new import.

## Acceptance checks

Run the 5,000-row fixture through a proxy with a 60-second read timeout. Check the immediate response,
progress and final report. Cover duplicate submission, tenant changes, revoked access, queue saturation,
lost polling responses, worker exceptions, rollback and cleanup of retained bytes and authentication.
Verify that neither the upload nor the password appears in database rows, temporary job files or logs.
