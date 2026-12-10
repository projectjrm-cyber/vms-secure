# Visitor Management System

A web application for registering visitors, routing visit requests to officers through WhatsApp, and recording checkouts. Staff use the visitor dashboard to register visitors and review visit history. Administrators manage the officer directory.

The application uses Java 17, Spring Boot 3.5, Spring Data JPA, PostgreSQL, Flyway, and the AWS SDK for Java. Spring Boot serves the frontend from `src/main/resources/static`.

## Run locally

Use Java 17 and PostgreSQL 16. Create a dedicated local application role and database with a PostgreSQL administrator on your development machine. Set the password interactively in psql.

```sql
CREATE ROLE vms_local LOGIN;
\password vms_local
CREATE DATABASE visitor_management_local OWNER vms_local;
```

Set local credentials before launching from IntelliJ or the repository. Set a separate upload directory if you already have legacy files to read.

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:VMS_LOCAL_DB_URL = 'jdbc:postgresql://127.0.0.1:5432/visitor_management_local'
$env:VMS_LOCAL_DB_USERNAME = 'vms_local'
$env:VMS_LOCAL_DB_PASSWORD = Read-Host 'Local PostgreSQL password'
.\mvnw.cmd spring-boot:run
```

Set the same variables in the IntelliJ run configuration for `VisitorManagementApplication`. Open `http://localhost:8080`. Flyway creates an empty schema and validates applied migrations. It does not create an administrator or demo office. Sign up on this isolated instance, have the local database owner promote the exact account to `SUPER_ADMIN`, and sign in again. Set up an officer using the existing officer directory.

Select `local,centralized` when rehearsing office-scoped workflows. Configure offices, tenures, user assignments and police station mappings from the Super Admin screens. Choose either provider in Settings. Local WhatsApp always uses mocked delivery in the provided profile.

### Docker development

Copy `.env.local.example` to `.env.local` and set `VMS_LOCAL_DB_USERNAME` and `VMS_LOCAL_DB_PASSWORD`. To rehearse office-scoped workflows, also set `VMS_LOCAL_PROFILES=local,centralized`. Run `docker compose --env-file .env.local up --build -d` from this repository, then open `http://localhost:8080`. Compose runs PostgreSQL 16 on the private network. The `local-db` and `local-attachments` named volumes survive container recreation and normal shutdown. Use `docker compose --env-file .env.local down` to stop the stack.

### Build and test

Point `VMS_LOCAL_DB_URL` at a disposable PostgreSQL 16 database before running `.\mvnw.cmd test` or `.\mvnw.cmd package`. Set `VMS_CHECKOUT_ENABLED=false` and `VMS_WHATSAPP_WORKER_ENABLED=false` for a rehearsal. The release uses one JAR and one Dockerfile for both environments.

## Centralized VMS migration rehearsal

Use a disposable restored database. The normal profiles still support existing single-office deployments. Both environment profiles run Flyway and validate the schema. Review the legacy schema and confirm a recoverable backup before enabling a baseline override.

For a legacy schema with no Flyway history, use baseline version 0 after confirming the schema is the expected legacy baseline. The first migration is additive. It does not infer office assignments, merge visitor profiles, or rewrite recorded officer names. The production migration and data backfill are separate release steps.

Run migration rehearsals with the local profile and a disposable JDBC URL.

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local,migration'
$env:SPRING_FLYWAY_BASELINE_ON_MIGRATE = 'true'
$env:SPRING_FLYWAY_BASELINE_VERSION = '0'
.\mvnw.cmd test
```

Use the baseline override only for the reviewed legacy database. After the migration is recorded, omit both baseline variables. Keep the active Twilio webhook URL exactly aligned with the public base URL configured in VMS.

### Staging the office workflows

Use `local,migration,centralized` in an isolated staging database to test office operations after applying the schema. With a department-approved Super Admin test account, create office records and configure the initial incumbent, office users, and police station mappings through the Super Admin APIs under `/api/admin/offices`. Existing officer creation remains in the officer directory. The incumbent portrait endpoint accepts a JPEG or PNG file as multipart field `photo`.

Use the existing dashboard and visitor form with an assigned office account. The dashboard loads the current incumbent and jurisdiction from the server. Unassigned accounts cannot access the office workflows. In this staging profile, WhatsApp decisions require a signed reply referencing the notification message. Validate this with the configured Twilio test account before release. Historical backfill is a separate release step.

Super Admins can use **Officers and Tenures** in the officer directory to replace an incumbent. Replacements take effect on the current India date and preserve visit attribution. Pending and approved visits without a checkout appear separately under **Handed-over Visits**, where the assigned officer can decide pending requests and office staff can record checkout. Grant the replacement officer access using the office user assignment API. Older WhatsApp messages do not authorize a decision on a visit transferred to another tenure.


### Centralized reporting in staging

The Dashboard uses office, date, and tenure filters. Reports exports the same filtered aggregate results as CSV. A Super Admin can view the Audit Logs and record or revoke historical grants against a departmental authorization reference. Current-incumbent, previous-incumbent, and historical-export permissions are separate. A grant may apply to one office or all offices allowed for that account.

Use **Centralized Visitor History** from the sidebar or next to the mobile-number lookup on Visitor Entry. Office and tenure grants determine which visits are visible. Commissioner-office users must search by mobile or a specific visitor profile. A visitor summary counts only records the signed-in user is authorized to see. History and CSV access are recorded in the audit trail. Historical rows remain read-only.


### Release checklist for existing records

1. Use an authorized legacy snapshot to restore into an isolated PostgreSQL database. Confirm the JDBC migration and runtime accounts own the application tables, or have the approved equivalent permissions. Migrations enable row-level security on the application tables without public policies and remove direct access from Supabase public API roles. Inventory legacy photo and ID file paths and back up any referenced files separately from the database. Backfill preserves those paths and database-stored bytes.
2. Pause visitor writes and scheduled checkout during backfill rehearsal and cutover. Set `VMS_CHECKOUT_ENABLED=false` for the migration process. Run Flyway against the reviewed database and confirm the expected migration version and history. Use the baseline override only once on a verified legacy schema.
3. Configure the authorized Super Admin, Commissioner office, five initial office assignments, and station jurisdictions from the departmental roster. Prepare `legacy_visit_backfill` with one reviewed row per unassigned legacy visit. Leave the tenure, station, or verified identity key blank when the source cannot establish it. A verified identity key is an opaque grouping key from departmental review. Do not group visits by mobile number alone.
4. Run `SELECT * FROM vms_preview_commissioner_backfill(<commissioner_office_id>);` and review the totals. Resolve missing or invalid mappings. Unknown tenure or unlinked identity counts are permitted after review. Confirm the expected number of visits, check-in/out dates, decision counts, and photo and ID attachment samples before applying.
5. With the approved database operator, run `SELECT vms_apply_commissioner_backfill(<commissioner_office_id>, <super_admin_user_id>, '<approval_reference>');`. Re-run the preview and reconcile the applied count, unchanged legacy fields, unresolved cases, and audit entry. The backfill is transactional and a successful repeat updates zero rows.
6. Verify sign-in and visit operations for one account per office, historical permission grants, legacy attachment availability, pending visit handling, and Twilio on staging. Before enabling `prod`, get cutover approval and confirm the backup can be restored. Restart with scheduled checkout enabled when approved. If rollback is needed after multi-office writes begin, keep maintenance mode in place until an office-scoped recovery plan is ready. The older single-office application must not serve the shared multi-office database.

## WhatsApp settings and provider setup

Open **Manage Officers → Settings** as Super Admin. The global setting is initially **No**, with **Twilio** selected. Choose the target provider, select **Yes**, and save. The application verifies credentials and templates using read-only provider requests before saving active settings and auditing the prior and new values. Choosing a provider while disabled records the preference. Enabling it performs validation.

- **Twilio** requires the account SID, auth token and WhatsApp sender. Configure an approved template SID for the single-office profile or on each verified office mapping. A default SID can be used for offices with a blank Twilio mapping. The existing template gets nine variables in this order: name, purpose, visit ID, station, previous visit count, current visit ordinal, visit date, ID last four, and last visit date. Set the inbound webhook to `<public URL>/api/whatsapp/webhook`. The application supplies `<public URL>/api/whatsapp/status` on each outgoing request. Use approved quick replies, signed callbacks and a reply that refers to the original message. [Twilio ContentSid requirements](https://www.twilio.com/docs/api/errors/21654)
- **Meta** requires the access token, app secret, a generated webhook verify token, sender phone-number ID, WhatsApp Business Account ID, supported Graph API version, approved template name and template language. Create nine positional body variables in the same order, with three quick replies at indexes 0, 1 and 2 for Approve, Reject and Meet PA. Subscribe to the WhatsApp `messages` webhook at `<public URL>/api/whatsapp/meta/webhook` and confirm the app can access the sender and template. The office Twilio template field can be left blank for Meta. [Meta WhatsApp platform](https://developers.facebook.com/documentation/business-messaging/whatsapp/overview) [Meta template reference](https://developers.facebook.com/docs/graph-api/reference/whats-app-business-account/message_templates/)
- **Routing and approval.** Verify the recipient against the current office assignment. Existing mappings remain scoped to their office and incumbent. Moving to a new incumbent requires verifying the new mapping. The current officer can approve or reject a pending visit from the dashboard. The single-office profile grants this action to administrators. Pass printing works for pending visits and displays the existing authorization status.
- **Switching an enabled provider.** Populate the target environment and restart as needed before switching in Settings. Keep the old inbound webhook credentials and routes available for outstanding messages. Already submitted messages retain their original provider and recipient. The switch applies at the next job claim. An in-flight send can finish with the original provider. A previous provider rejection does not trigger fallback to another provider.
- **Dispatch behavior.** Registration commits the visit and its queued work together. A response marked queued means the provider has yet to confirm acceptance. Only a signed delivery callback can confirm delivery. Disabling WhatsApp skips jobs still queued at the time of the change. Turning it back on does not replay them. HTTP 429 is retried with a delay and a limit. Timeout, provider 5xx and interrupted in-flight sends with an uncertain result are marked unknown and require reconciliation in the provider console before any manual resend. No automatic fallback message is sent.

## Runtime configuration and secrets

To manage Twilio and Meta credentials from **Settings**, supply `VMS_WHATSAPP_CONFIG_KEY` as a base64-encoded 32-byte random key. Keep it in Secrets Manager and inject it when starting the AWS service. Use the same key on every application instance that shares the database. Keep a recoverable copy of the key with the database recovery plan. Existing environment credentials remain usable until a provider is configured through Settings.

After deploying this release and applying Flyway V15, a Super Admin can select **Yes**, choose a provider, fill in its configuration, and save. Leave existing fields blank to retain their values. Stored values are encrypted with AES-GCM and are never returned to the screen. Production validates the candidate before saving. Subsequent sends and signed callback checks read the current configuration, so a successful save needs no build or restart. Submissions already in progress may finish with the old configuration. Coordinate signing-secret changes with the provider because callbacks signed with the retired secret will fail signature validation. Changing the encryption key itself requires migrating the stored ciphertext first.

Copy the [local example](.env.local.example) or [production example](.env.prod.example) when configuring your environment. Omit unused empty assignments. Spring reads process environment variables. The files are examples, and Java does not source them automatically.

| Purpose | Settings |
| --- | --- |
| Local | `VMS_LOCAL_DB_URL`, `VMS_LOCAL_DB_USERNAME`, `VMS_LOCAL_DB_PASSWORD`, optional `VMS_LOCAL_UPLOAD_DIR` (defaults to `./.vms-data/attachments`), `VMS_LOCAL_PORT` and `VMS_LOCAL_PUBLIC_URL`. Local URLs accept only loopback hosts or the Compose service `db`, with an explicit port. |
| AWS production | `SPRING_PROFILES_ACTIVE=prod`, `VMS_PROD_DB_URL`, `VMS_PROD_DB_USERNAME`, `VMS_PROD_DB_PASSWORD`, `AWS_REGION`, `VMS_S3_BUCKET`, and a public HTTPS `VMS_PUBLIC_URL`. Use PostgreSQL 16 on EC2 or an external PostgreSQL endpoint such as RDS. Use TLS verification for remote database connections. |
| Attachment settings | Optional `VMS_S3_PREFIX`, `VMS_S3_LEGACY_BUCKET`, `VMS_S3_LEGACY_SOURCE_BUCKET`, `VMS_S3_LEGACY_PREFIX`, `VMS_MAX_FILE_SIZE` (8 MB), `VMS_MAX_REQUEST_SIZE` (16 MB), and `VMS_WHATSAPP_PHOTO_ENABLED` (off by default). |
| WhatsApp | Twilio variables in the provider instructions and optional `VMS_TWILIO_CALLBACK_BASE_URLS`. For Meta, set `VMS_META_ACCESS_TOKEN`, `VMS_META_APP_SECRET`, `VMS_META_VERIFY_TOKEN`, `VMS_META_PHONE_ID`, `VMS_META_BUSINESS_ID`, `VMS_META_GRAPH_VERSION`, `VMS_META_TEMPLATE`, and optional `VMS_META_LANGUAGE`. |
| Workers | `VMS_WHATSAPP_WORKER_ENABLED`, `VMS_WHATSAPP_TIMEOUT_SECONDS` (5), `VMS_WHATSAPP_MAX_ATTEMPTS` (3), `VMS_WHATSAPP_POLL_MS` (2000), and `VMS_CHECKOUT_ENABLED`. |

On EC2, use an instance profile with IAM permissions scoped to the configured bucket and prefixes. The S3 SDK uses its default credential chain. Enable S3 Block Public Access, owner-enforced object ownership, encryption and versioning. Grant the instance role `s3:GetObject`, `s3:PutObject`, and `s3:DeleteObject` on the current prefix. Use `s3:GetObject` only for legacy prefixes or buckets that should remain read-only. Grant applicable KMS permissions for a customer-managed key. Live IAM and bucket access must be checked in staging. [AWS Java SDK default credentials](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/credentials-chain.html)

Keep PostgreSQL credentials and provider secrets in AWS Secrets Manager. On EC2, inject JSON fields into the service process environment with your deployment launcher or service manager. The instance role used by that launcher needs `secretsmanager:GetSecretValue` for the specific secret ARNs and applicable KMS decryption permissions. The placeholders `VMS_DATABASE_SECRET_ID`, `VMS_TWILIO_SECRET_ID`, and `VMS_META_SECRET_ID` belong to the launcher. For example, an approved EC2 launcher can use `aws secretsmanager get-secret-value --secret-id "$VMS_DATABASE_SECRET_ID" --query SecretString --output text` and read the returned JSON with an in-memory parser to populate the database environment variables. Use the same method for the selected provider and any old provider still receiving callbacks. Launch Java only after required database values are present. Disable shell tracing and keep secret values out of application arguments, saved environment files, and log output. Missing or invalid WhatsApp credentials are reflected in dispatch status. Restart after rotating injected secrets. Retain the existing CloudWatch agent or container log forwarding when available. [EC2 IAM roles for AWS SDK credentials](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/ec2-iam-roles.html)

Production uses centralized office access by default. Confirm an authorized Super Admin and assigned office accounts exist before enabling user traffic. A blank installation requires an approved operator to provision a user with a VMS-compatible PBKDF2 credential and promote the verified account. For a restored database, rotate or deactivate default or reused administrator credentials and invalidate old sessions.

## Attachments, privacy and recovery

New JPEG and PNG uploads are validated, stripped of original metadata, resized to at most 1,600 pixels on the longest edge, and stored as JPEG. ID proofs also support PDF downloads. The database stores a logical key and media type. The local filesystem and private S3 implementations use the same registration and authorized retrieval endpoints. Existing database bytes and recorded legacy paths remain readable under existing office authorization. Direct static file serving has been removed.

Registration checks the receipt before writing files. Each new file is persisted before its reference commits. A failed file write aborts registration. On database rollback the application attempts to delete files created by that request. A crash, ambiguous commit, or failed cleanup can leave an unreferenced file. Compare storage keys with committed photo and proof keys after a grace period with registration quiesced. Keep legacy files and unresolved candidates out of cleanup. Review and archive confirmed orphans before any operator deletion.

No photo migration is required to upgrade. For local and S3 moves, copy legacy files without changing the old references where possible. Configure the legacy prefix and read bucket for historical reads. After copying objects into a company bucket, set `VMS_S3_LEGACY_SOURCE_BUCKET` to the previous bucket name if historical records embed it. VMS resolves those references against the configured read bucket. For legacy local absolute paths or other URL formats, inventory and map references on a restored database before cutover. For optional binary extraction, export each original byte array with its visit ID, content type and SHA-256, upload it to private storage under a unique logical key, re-read and verify the checksum, and only then update the corresponding key in PostgreSQL. Keep the original values and backup through the approval and rollback window.

For optional WhatsApp photos, configure a dedicated approved image-header template first. Twilio expects the expiring photo URL as content variable 10 in the media header, and Meta uses an image header with the original nine body variables. VMS issues a 15-minute S3 GET URL for the visitor photo only. A recipient or service holding that link can read it until expiry. Keep links out of logs and never include ID proofs. Verify provider fetch timing and the approved template in staging before enabling this setting.

## AWS account migration and cutover

1. Provision the company-account network, PostgreSQL instance, image registry, workload, HTTPS ingress and any required legacy attachment storage. Inventory source dependencies and reuse deployment Terraform if maintained outside this repository. Use company execution and task roles. Use temporary role credentials and the default AWS credential chain for migration tooling.
2. Recreate secrets in the company account. Configure the target database endpoint, application URL, region, environment, optional attachment bucket and destination secret identifiers. Provision confirmed Super Admin access before go-live. Review legacy bootstrap accounts and rotate any previously published password.
3. Restore a source database backup into an isolated target, including the Flyway journal and sequences. Rehearse application startup and migrations using the selected profile. Inventory legacy files referenced by paths in the database. Copy any existing S3 data to the destination bucket with a migration role authorized for the relevant source and destination prefixes and KMS keys. Preserve keys, ownership, metadata and checksums where applicable. Restore legacy files to the mount expected by the existing application. Copy both current and legacy S3 objects in addition to the database backup. Historical database attachment bytes transfer with the PostgreSQL backup.
4. Deploy the same tested Docker image by digest. Initially set `VMS_WHATSAPP_WORKER_ENABLED=false` and `VMS_CHECKOUT_ENABLED=false` on the destination. Verify record counts and sequences, office hierarchy, tenure mappings, history permissions, attachments, open visits, notification settings and queue counts. Confirm approved templates and outbound routing with mocked or staging integrations.
5. At the approved maintenance window, stop writes and both scheduled jobs in the source environment. Let in-flight notifications settle and reconcile any ambiguous sends. Take the final database snapshot and file delta, restore to the target and recheck integrity. Keep delivery processing disabled on the source after traffic switches. Independently restored databases must never dispatch the same copied queue.
6. Update DNS and the canonical application URL, preserve HTTPS, and update both providers' inbound and delivery webhook URLs where configurable. Route previous callback hostnames for already submitted messages to the authoritative application and list those Twilio base URLs in `VMS_TWILIO_CALLBACK_BASE_URLS`. Keep the provider credentials used to sign those callbacks configured. Verify login and logout, registration and printing, approval, checkout, dashboard and reports for representative offices. Verify callback attribution and enable background processing only on the approved destination.
7. For rollback, pause target writes and scheduled work first. Reconcile target-only writes, attachments and provider submissions before moving traffic. Restore one authoritative database and matching files. Reapply the prior DNS, webhook and runtime configuration, then enable only the worker for the authoritative environment. Keep both accounts and backups available until reconciliation and rollback sign-off are complete. An older build cannot read attachments recorded only as V14 logical keys. Reconcile post-cutover files and data into a format the selected rollback build can read before switching traffic.

## Flyway release procedure

- Empty database — Flyway applies `B0` to create the pre-Flyway tables, then applies V1 through V14. Hibernate validates the result.
- Existing Flyway database — Keep the migration journal and verify checksums. Earlier migrations retain their original scripts and V14 adds two attachment keys plus expiry for inferred legacy registration receipts. It does not rewrite existing visit, photo, permission, or notification records.
- Existing unversioned legacy database — Restore a tested backup first. Verify that the existing schema matches the pre-V1 baseline. Set `SPRING_FLYWAY_BASELINE_ON_MIGRATE=true` with baseline version 0 for that reviewed migration only, then remove the override. Use an approved release window and run one migration task against the authoritative database before reopening traffic.
- Back up PostgreSQL with the Flyway journal and sequences. Back up current and legacy storage independently, and verify that both restore before release. Flyway clean and automatic Hibernate schema changes are disabled. The old SQL initialization files are retained as inactive compatibility references.

## Verification

| Area | Result | Evidence |
| --- | --- | --- |
| Local startup and Hikari | PASS | PostgreSQL 16, fresh B0–V14 initialization, local startup without AWS, and a 2,500 ms Hikari override. |
| V13 upgrade and preservation | PASS | A synthetic representative PostgreSQL backup was restored and migrated through V14. Existing users, office hierarchy, tenures, visits, attachment bytes, historical audit events, notification settings, outbox records, and V1–V13 checksums matched. The packaged application restarted against the migrated database. |
| Core regression | PASS | 25 local tests and 12 selected centralized tests on disposable databases. Exercises explicit and inferred idempotency, concurrent decisions, office authorization and routing, WhatsApp state transitions, historical callbacks, login and logout, checkout, and failed writes. The centralized suite expects an empty business fixture. The separate restore verification uses checksums for populated data. |
| File storage | PASS | Packaged local upload, retrieval, and byte-identical retrieval after restart. Spring integration tests cover historical database photos, failed writes, rollback cleanup and retry. Automated S3 tests use SDK mocks for upload, retrieval, legacy references, and failures. |
| Production configuration | PASS | Packaged startup rejected missing S3 configuration. With fixture configuration and a disposable database, `prod` migrated and restarted without AWS access. |
| Docker | MANUAL VERIFICATION REQUIRED | Compose configuration passed. The Docker engine was unavailable for runtime validation. |
| Live AWS, WhatsApp, and physical printing | MANUAL VERIFICATION REQUIRED | Verify EC2 roles, secret injection and rotation, private S3 access and migration, staged provider photo fetch and signed callbacks, browser refresh and network retry, site printer failure and reprinting, and a restore rehearsal using an approved copy of actual deployment data. |

A first run of the centralized tests against the populated restore returned **FAIL** on two expected-count assertions, since those tests assume an empty business fixture. Both passed on the dedicated clean fixture. The separate packaged restore and data checksum verification passed against a fresh copy of the populated fixture.

### Peak registration measurements

Each concurrent user had its own local account and registered a separate visitor with a 554,512-byte JPEG. Measurements use MockMvc, local filesystem storage and PostgreSQL, with WhatsApp disabled. They exclude network transport and S3 latency. Memory is sampled JVM heap and CPU is total application-process CPU during the batch.

| Concurrent users | p50 | p95 | Max | Failed | Duplicates | Peak active DB connections | Peak JVM heap | Batch CPU |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 5 | 125 ms | 148 ms | 148 ms | 0 | 0 | 4 | 155 MiB | 750 ms |
| 10 | 167 ms | 220 ms | 220 ms | 0 | 0 | 5 | 229 MiB | 860 ms |
| 20 | 333 ms | 403 ms | 433 ms | 0 | 0 | 7 | 338 MiB | 2,188 ms |

### Production release blockers

Complete the live checks in the verification table before approving deployment. Confirm the S3 and Secrets Manager IAM policies, verified officer recipients, an authorized Super Admin, the database and storage restore plan, and the worker cutover. Use test recipients for provider staging. No production AWS resources or credentials were used for the implementation.

## Files changed for environment separation

- Configuration and setup — `.env.example`, `.env.local.example`, `.env.prod.example`, `.gitignore`, `compose.yaml`, `pom.xml`, `README.md`, `application.properties`, `application-local.properties`, `application-prod.properties`, and `META-INF/spring.factories`.
- Startup and access — `EnvironmentValidation.java`, `S3Configuration.java`, and `MvcConfig.java`. Removed `LocalDatabaseConfig.java` in favor of standard Spring datasource binding.
- Migrations — `B0__legacy_schema.sql` and `V14__storage_and_legacy_retries.sql`.
- Attachments and retries — `FileStorage.java`, `LocalFileStorage.java`, `S3FileStorage.java`, `VisitorAttachments.java`, `Visitor.java`, `VisitorController.java`, and `VisitorRegistration.java`.
- Approvals and providers — `AuthService.java`, `WhatsAppController.java`, `WhatsAppWebhookController.java`, `WhatsAppOutbox.java`, and `MetaWhatsAppProvider.java`.
- Tests — `EnvironmentValidationTests.java`, `FileStorageTests.java`, `PhotoFixture.java`, `WhatsAppRegistrationTests.java`, and `CentralizedOfficeTests.java`.
