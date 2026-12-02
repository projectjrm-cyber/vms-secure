# Visitor Management System

A web application for registering visitors, routing visit requests to officers through WhatsApp, and recording checkouts. Staff use the visitor dashboard to register visitors and review visit history. Administrators manage the officer directory.

The application uses Java 17, Spring Boot 3.5, Spring Data JPA, PostgreSQL, and the Twilio Java SDK. Spring Boot serves the frontend from `src/main/resources/static`.

## Run locally

Install JDK 17 and start PostgreSQL. Create a separate database named `visitor_management_local` and give your local PostgreSQL user permission to create tables. From the repository root, start the application in PowerShell.

```powershell
$env:VMS_LOCAL_DB_USERNAME = 'your-local-postgres-user'
$env:VMS_LOCAL_DB_PASSWORD = Read-Host 'Local PostgreSQL password' -MaskInput
.\mvnw.cmd spring-boot:run
```

Set `VMS_LOCAL_DB_URL` if your local database uses a different name, host, or port. The default is `jdbc:postgresql://localhost:5432/visitor_management_local`. In IntelliJ IDEA, set the same variables in the run configuration for `VisitorManagementApplication`.

The app uses the `local` profile by default. It seeds a demo officer and stores new visitor photos in PostgreSQL. The legacy upload folder defaults to `target/local-visitor-data`. Set `VMS_LOCAL_UPLOAD_DIR` to keep legacy files outside the build directory. Hibernate updates the local schema at startup, and the daily checkout job closes eligible visits at 6:00 PM IST.

| Page | Local URL |
| --- | --- |
| Staff login | http://localhost:8080/ |
| Visitor dashboard | http://localhost:8080/dashboard |
| Officer administration | http://localhost:8080/admin |

## WhatsApp approvals

Local WhatsApp delivery is off by default. To test delivery locally, use separate Twilio test credentials and test recipients. In the local profile, prefix the Twilio variables in the table with `VMS_LOCAL_` (for example, `VMS_LOCAL_TWILIO_ACCOUNT_SID`) and use `VMS_LOCAL_PUBLIC_URL` for the public HTTPS tunnel URL. Point the test account's webhook to that URL to exercise the full reply flow. On Render, use the names in the table as shown.

| Variable | Value |
| --- | --- |
| `TWILIO_ACCOUNT_SID` | Twilio Account SID |
| `TWILIO_AUTH_TOKEN` | Twilio authentication token |
| `TWILIO_WHATSAPP_NUMBER` | Twilio WhatsApp sender |
| `TWILIO_TEMPLATE_SID` | Twilio Content SID for the visitor notification template |
| `VMS_PUBLIC_URL` | Public HTTPS base URL used in approval links |

To receive inbound WhatsApp replies, configure Twilio to send a POST request to `/api/whatsapp/webhook` on the public base URL.

## Build and test

```powershell
.\mvnw.cmd test
.\mvnw.cmd package
```

Before running tests, point `VMS_LOCAL_DB_URL` to a separate local PostgreSQL test database. Startup can update the schema and close overdue visits. The package command creates the application JAR in `target/`. The root-level `Dockerfile` builds a container image.

## Render configuration

Set `SPRING_PROFILES_ACTIVE=render` and supply the three `SPRING_DATASOURCE_*` variables and four `TWILIO_*` variables listed above in the service environment. Use a `jdbc:postgresql://` URL for the datasource. Spring Boot reads the runtime `PORT` and uses `RENDER_EXTERNAL_URL` for public links unless `VMS_PUBLIC_URL` is set. The Render profile skips the local demo officer seed. Keep the Render database and Twilio variables in the Render dashboard and the `VMS_LOCAL_*` variables in your local run configuration.

## Centralized VMS migration rehearsal

Use a disposable restored database. The normal profiles still support existing single-office deployments. Add the migration profile after reviewing the legacy schema and confirming a recoverable backup. This profile runs Flyway, validates the schema, and disables Hibernate schema updates and startup seed scripts.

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
2. Pause visitor writes and scheduled checkout during backfill rehearsal and cutover. Set `VMS_CHECKOUT_ENABLED=false` for the migration process. Run the migration profile against the reviewed database, without the centralized profile, and confirm Flyway versions 1 through 6 applied successfully. Use the baseline override only once on a verified legacy schema.
3. Configure the authorized Super Admin, Commissioner office, five initial office assignments, and station jurisdictions from the departmental roster. Prepare `legacy_visit_backfill` with one reviewed row per unassigned legacy visit. Leave the tenure, station, or verified identity key blank when the source cannot establish it. A verified identity key is an opaque grouping key from departmental review. Do not group visits by mobile number alone.
4. Run `SELECT * FROM vms_preview_commissioner_backfill(<commissioner_office_id>);` and review the totals. Resolve missing or invalid mappings. Unknown tenure or unlinked identity counts are permitted after review. Confirm the expected number of visits, check-in/out dates, decision counts, and photo and ID attachment samples before applying.
5. With the approved database operator, run `SELECT vms_apply_commissioner_backfill(<commissioner_office_id>, <super_admin_user_id>, '<approval_reference>');`. Re-run the preview and reconcile the applied count, unchanged legacy fields, unresolved cases, and audit entry. The backfill is transactional and a successful repeat updates zero rows.
6. Verify sign-in and visit operations for one account per office, historical permission grants, legacy attachment availability, pending visit handling, and Twilio on staging. Before enabling `render,migration,centralized`, get cutover approval and confirm the backup can be restored. Restart with scheduled checkout enabled when approved. If rollback is needed after multi-office writes begin, keep maintenance mode in place until an office-scoped recovery plan is ready. The older single-office application must not serve the shared multi-office database.
