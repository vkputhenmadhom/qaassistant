# QA ASSISTANT

## Configuration

Set `QAST_DB_USERNAME` and `QAST_DB_PASSWORD` to the PostgreSQL credentials
before starting the application. The database URL is configured under
`spring.datasource.url`.

Docker Compose reads these values from `.env` automatically. The file is
gitignored; create it locally with `QAST_DB_USERNAME` and `QAST_DB_PASSWORD`.
To run the application from a shell using the same values, export them first:

```sh
set -a
. ./.env
set +a
```

## API errors

Error responses have an `error` field with a client-safe message. Invalid
requests return HTTP 400, invalid model responses or AWS SDK failures return
HTTP 502, and unexpected failures return HTTP 500. Detailed upstream and
unexpected errors are logged on the server. Validation errors include field
names and constraint messages, for example `question: must not be blank`.

## Admin operations

Set `QAST_ADMIN_USERNAME` and `QAST_ADMIN_PASSWORD` in the environment before
starting the application. The application refuses to start if either is empty.
The admin endpoints require HTTP Basic authentication using those credentials.
Use HTTPS outside local development; Basic authentication does not encrypt
credentials.

To call `POST /admin/ingest` or `DELETE /admin/vectors`, first authenticate to
`GET /admin/csrf`. Retain its `XSRF-TOKEN` cookie and send both that cookie and
the response body's `token` value in the `X-XSRF-TOKEN` header with the
authenticated request.

`DELETE /admin/vectors` deletes **all rows** in the configured PGVector table,
including rows not created by this application, and returns a `deleted` count.
After a reset, call `POST /admin/ingest` to load the remaining notes. Do not
run ingestion and reset concurrently.

Re-ingestion replaces chunks for existing notes but does not remove chunks
belonging to deleted notes; use a full reset and re-ingest to remove orphans.

## What I'd change for production

- Replace the single environment-supplied admin account with centralized
  authentication, individual administrator identities, and audit logging.
- Enforce HTTPS and restrict network access to the admin endpoints.
