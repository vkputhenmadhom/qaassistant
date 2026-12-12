# QA Assistant

A Spring Boot question-answering API for Markdown notes. It embeds notes with
Amazon Titan, stores vectors in PostgreSQL with pgvector, and uses Amazon
Bedrock Converse to answer questions with retrieved context.

## Tech stack

| Area | Technology |
|---|---|
| Language and build | Java 21, Maven (wrapper) |
| Framework | Spring Boot 4.2.0: Web MVC, Validation, Security, Actuator |
| AI framework | Spring AI 2.1.0: `ChatClient`, `QuestionAnswerAdvisor`, `@Tool` tool calling, structured output, prompt templates |
| Chat model | Anthropic Claude Haiku 4.5 on Amazon Bedrock (`in.` inference profile, `ap-south-1`) via the Converse API; Amazon Nova Lite was used for comparison |
| Embeddings | Amazon Titan Text Embeddings V2 (1024 dimensions) |
| Vector store | PostgreSQL 17 with pgvector (HNSW index, cosine distance), run with Docker Compose |
| Ingestion | Spring AI Markdown document reader and token text splitter |
| Safety | Amazon Bedrock Guardrails through `ApplyGuardrail` (AWS SDK for Java v2) |
| Tool data | Apache Commons CSV, for the course catalog |
| Evaluation | In-process Spring evaluation runner and guardrail script in `eval/` |

## Prerequisites

- Java 21, Docker with Compose, and AWS credentials available to the AWS SDK.
- Access to Bedrock in `ap-south-1`, with permission to invoke the configured
  Titan embedding model and Anthropic Claude Haiku inference profile. If
  guardrails are enabled, permission to apply the configured guardrail is also
  required. Bedrock requests can incur charges.
- A free local port 5432 for PostgreSQL and port 8080 for the application.

## Setup and run

1. Create a local `.env` file in the project root (it is gitignored) and
   replace the placeholders with your own credentials:

   ```dotenv
   QAST_DB_USERNAME=<postgres-username>
   QAST_DB_PASSWORD=<postgres-password>
   QAST_ADMIN_USERNAME=<admin-username>
   QAST_ADMIN_PASSWORD=<admin-password>
   ```

   Do not commit this file or use example credentials in production. Docker
   Compose and Spring Boot load `.env` from the working directory. Spring also
   accepts these values from environment variables, which take precedence.
   The application requires non-empty admin credentials.

2. Configure AWS credentials using the AWS SDK's standard credential chain
   (for example, an AWS profile). The model IDs, region, database URL, corpus
   location, and prompt locations are in `src/main/resources/application.yaml`.
   The corpus glob `file:docs/corpus/*.md` is relative to the application's
   working directory.

   Guardrails are enabled by default. Configure a guardrail ID and version for
   your AWS environment, or explicitly disable the checks for local
   development as described in [Bedrock guardrails](#bedrock-guardrails).

3. From the project root, start the database, then the app:

   ```sh
   docker compose up -d
   ./mvnw spring-boot:run
   ```

   The configured datasource is `jdbc:postgresql://localhost:5432/qast`. Schema
   initialization is enabled for the default `public.vector_store` table.
   Compose currently defines no persistent database volume; removing or
   recreating the container can discard stored vectors.

## Try the API

In another terminal, set the admin username for the examples below. `curl`
will prompt for the password rather than putting it in the command history:

```sh
read -r -p "Admin username: " QAST_ADMIN_USERNAME
export QAST_ADMIN_USERNAME
```

Ingest the Markdown files in `docs/corpus`:

```sh
curl -sS -u "$QAST_ADMIN_USERNAME" -X POST http://localhost:8080/admin/ingest
```

The response contains `files` and `chunks` counts. Ingestion reads Markdown
sections, splits with a 200-token chunk size and 50-token overlap, embeds each
file's chunks, then replaces its existing vectors. Markdown sections that are
already short may not be split further.

Ask a question:

```sh
curl -sS -X POST http://localhost:8080/ask \
  -H 'Content-Type: application/json' \
  -d '{"question":"What is the Bedrock Converse API?"}'
```

The response contains `answer`, `confidence`, and `citations`. Retrieval uses
up to four chunks with a similarity threshold of 0.2. The model generates the
answer and confidence; the application builds one citation per retrieved
chunk using its source, first 150 characters, and score when available. Thus a
source may appear more than once. Bad citation entries are skipped; when no
documents are retrieved, citations are empty.

**Known limitation:** quotes are chunk prefixes, not necessarily the sentence
supporting the answer; relevant text may appear later in the chunk. Citations
refer to retrieved notes, not the course catalog, and do not establish the
provenance of catalog information. The system prompt is
`src/main/resources/prompts/system.st` and the advisor template is
`src/main/resources/prompts/rag-template.st`. They instruct the model to use
documents and tool results as appropriate, including both for mixed questions.

## Course catalog

The application loads `src/main/resources/data/catalog.csv` at startup. The
`lookupCourse` tool lets the model look up a course code after trimming and
uppercasing it. Codes have at most nine characters: 2–5 letters, a hyphen,
then three digits (such as `AI-101`) or a letter and two digits (such as
`AIP-C01`). It returns the title, fee in INR, duration in weeks, and level, or
an error for an invalid or unknown code. Each call is logged with its input
(sanitized and truncated if necessary) and whether it succeeded. The prompt
directs the model to use the tool for course details and the notes for other
questions. CSV edits require an application restart, and invalid rows or
duplicate codes prevent startup.
The entries and fees are examples, not authoritative course information.

For example:

```sh
curl -sS -X POST http://localhost:8080/ask \
  -H 'Content-Type: application/json' \
  -d '{"question":"What is the fee and duration for AI-101?"}'
```

Invalid questions (blank or longer than 1,000 characters) and malformed
requests return HTTP 400. Model JSON and AWS SDK errors return 502; unexpected
errors return 500. Error responses include a client-safe `error` message.

## Bedrock guardrails

`app.guardrail.enabled`, `app.guardrail.id`, and `app.guardrail.version` are
configured in `application.yaml` and can be overridden with
`QAST_GUARDRAIL_ENABLED`, `QAST_GUARDRAIL_ID`, and `QAST_GUARDRAIL_VERSION`.
The guardrail is **enabled by default**. The configured ID is
environment-specific: set the ID and version to those of a guardrail in your
AWS account and configured Bedrock region, and grant `bedrock:ApplyGuardrail`
to the AWS credentials. Requests incur Bedrock charges. For example, add these
to `.env`:

```dotenv
QAST_GUARDRAIL_ENABLED=true
QAST_GUARDRAIL_ID=<guardrail-id>
QAST_GUARDRAIL_VERSION=<guardrail-version>
```

Set `QAST_GUARDRAIL_ENABLED=false` to bypass the checks for local development;
this disables guardrail protection. The guardrail client uses
`spring.ai.bedrock.aws.region`, currently `ap-south-1`. Change that property in
`application.yaml` or override it with the environment variable
`SPRING_AI_BEDROCK_AWS_REGION`. Restart the application after configuration
changes.

An input intervention returns HTTP 422 without calling the model. Output
blocks also return 422, while output anonymization replaces the answer with
the masked text. Logs record the source and policy names, not the checked text.
Guardrail checks cover the question and model answer only: **retrieved
documents, tool results, and citation quotes are not independently checked or
masked**. Do not rely on this as complete PII protection. Advisor debug logging
can expose prompts and responses; leave it disabled when handling sensitive
data.

### Recorded guardrail observations

![Comparison of guardrail results for prompt injection, sensitive information, and normal questions across Nova and Haiku](docs/images/guardrail-results.png)

These are recorded observations, not a guarantee of protection.

## Model evaluation

### Recorded comparison

Five runs on 10–12 Dec 2026 over the 15 questions in `eval/questions.yaml`,
comparing `in.anthropic.claude-haiku-4-5-20251001-v1:0` and
`apac.amazon.nova-lite-v1:0` in `ap-south-1` at temperature 0.2 with the
guardrail enabled. Costs use the prices in `app.pricing`, copied on 2026-12-09.

| Metric | Haiku 4.5 | Nova Lite |
|---|---|---|
| Accuracy | 15/15 in all runs\* | 9/15 in all runs\* |
| tool / both / invalid | 4/4, 2/2, 1/1 | 0/4, 1/2, 0/1 |
| p50 latency (end to end, including guardrails) | 2.1–2.4 s | 1.7 s |
| Cost per 1,000 requests (chat model only) | $2.43–2.44 | $0.10 |

\* One run used a `both-02` check copied from a model's earlier wording
("unified"), which failed correct answers from both models. It was replaced
with a fact from the source note ("messages"); the figures above use that check.

Findings:

- **Tool calling decides the comparison.** Nova never called the catalog tool
  for a plain course-code question in five runs. Retrieval finds no relevant
  notes for those questions (the same 927-token prompt each time), and Nova
  answers "I don't know" instead of calling the tool. For the ML-201 question it
  returned an empty answer in four of the five runs, which `AskService` now
  rejects as an invalid model response. Haiku called the tool every time.
- **Compare cost per correct answer, not per request.** Nova is about 24 times
  cheaper per request, partly because it skips the tool round trips that make
  Haiku's tool questions cost about 2,300 prompt tokens. Per correct answer,
  Nova costs about $0.17 per 1,000 against Haiku's $2.44.
- **Guardrails add about 0.9 s per request.** The model call plus retrieval
  takes about 0.7–1.5 s (from the `UsageLoggingAdvisor` log), while the full
  request takes 1.7–2.4 s. The difference is the two `ApplyGuardrail` calls;
  for Nova they take longer than the model call. Guardrail and embedding
  charges are not included in the costs above.
- **Limits of this evaluation.** Keyword checks do not catch general-knowledge
  additions: Haiku expanded "PCF" to "Pivotal Cloud Foundry" in every run,
  although the note only says "PCF". A check copied from model wording failed
  correct answers in one run. Fifteen questions are a small sample.

**Decision:** Claude Haiku 4.5 stays the default, because it is the only model
that reliably uses the catalog tool. Nova Lite would only suit notes-only RAG.

After setting up and ingesting the corpus, run from the project root:

```sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=eval
```

The `eval` profile runs `eval/questions.yaml` sequentially against the two
models in `application-eval.yaml`, writes a timestamped CSV per model under
`eval/results`, prints a summary, and exits. Configure the models or paths via
`app.eval.models`, `app.eval.questions-file`, and `app.eval.output-dir`. The normal
database, AWS and guardrail requirements still apply; both
model profiles must be accessible. Evaluation invokes Bedrock and incurs charges.
The evaluation profile runs without a web server. Tool-call detection uses a
shared counter and assumes no other code invokes the catalog during a run.
Before scoring, it sends the first question once to each model as a warm-up;
warm-up failures are logged and warm-up requests incur Bedrock charges.
Corpus ingestion is manual through `/admin/ingest`, not a startup task; the
eval uses existing vectors and does not re-embed the corpus. Retrieval still
embeds each question, including warm-ups, and incurs embedding charges.

Run the evaluation two or three times before drawing conclusions: at
temperature 0.2, answers and tool calls can vary. Runs started in the same
minute require separate output directories to avoid filename collisions. If
Bedrock throttles requests, the affected rows are recorded as errors; reduce
the request rate or add a delay between questions before rerunning.

Scores require listed `mustContain` facts, absence of `mustNotContain` facts, expected citation and actual catalog tool
call where specified. Matching is case-insensitive and ignores commas and
spaces between digits. Out-of-scope and invalid answers must signal that the
answer is unknown, for example "don't know" or "not found"; the unknown-course
case also rejects the configured `mustNotContain` value `INR`. This is a
heuristic and does not catch every possible guessed fee.
These are heuristic checks, not semantic judgments. Blocked out-of-scope requests pass with
reason `blocked-by-guardrail`; other blocked requests and errors fail. The CSV includes tool-call status, error class,
token counts and failure reasons, and leaves unknown costs empty; answers are
truncated to 120 characters. CSVs may contain
sensitive answer text. Output filenames use the model ID without periods or
colons and a minute-resolution timestamp; an existing file is never overwritten.

Latency covers the full request, including guardrails and retrieval; p50 and
p95 use nearest-rank percentiles over `outcome=ok` rows only, with coverage
reported; both are `unknown` when there are no successful requests. Token usage
comes from the chat response and includes tool-calling rounds. Prompt and completion averages use only requests
with known token usage and report coverage. Average cost covers chat-model
tokens only, excluding embeddings and guardrails; cost per 1,000 is that
average multiplied by 1,000. Both use only rows with known costs and report
their coverage; they are `unknown` when no costs are known. Because blocked or
failed requests can incur charges without reporting usage, these estimates may
understate actual costs.

## Admin operations and safety

Admin endpoints require HTTP Basic authentication using the configured admin
credentials. Use HTTPS outside local development; Basic authentication alone
does not encrypt credentials. **CSRF protection is currently disabled for
`/admin/**`**. Do not expose these endpoints to untrusted networks or browsers;
enable CSRF protection before production use.

Re-ingestion replaces chunks for files that still exist, but chunks from
deleted notes remain. To remove all stored vectors and then reload the current
notes, an authenticated administrator can call `DELETE /admin/vectors`,
followed by `POST /admin/ingest`. **The delete removes every row in the
configured vector table**, including rows not created by this application.
Do not run reset and ingestion concurrently.

Embedding failures happen before deletion for the affected file, so its old
chunks remain. A failure during database replacement can still leave that file
missing or partially stored; earlier files may already have been replaced.
Deletion and insertion are not transactional.

## Tests

Run focused, mocked tests without calling Bedrock or deleting database rows:

```sh
./mvnw -Dtest=BedrockRuntimeConfigTests,GuardrailServiceTests,CatalogToolsTests,AskServiceTests,AskControllerTests,AskErrorHandlingTests,ChatClientConfigTests,IngestionServiceTests,VectorResetServiceTests,ConfigurationTests,AiExceptionHandlerTests test
```

To run the full suite, start PostgreSQL and supply the datasource credentials
as described above:

```sh
./mvnw test
```

`QastApplicationTests` loads the application context and connects to the
configured database. **Known test discrepancy:** `AdminSecurityTests` expects
CSRF protection on admin mutations, while the current security configuration
excludes `/admin/**`; that test fails until the configuration or test is
updated.

An opt-in live test sends a synthetic question to Bedrock with an invalid model
ID and checks that the AWS error maps to HTTP 502:

```sh
./mvnw -Dtest=BedrockInvalidModelLiveTests -Dqast.live-bedrock-test=true test
```

It requires working AWS credentials and network access. The regular suite
skips this live test.

## What I'd change for production

- Enable CSRF protection for admin mutations, enforce HTTPS, and restrict
  network access to the admin endpoints.
- Replace the single admin account with centralized authentication,
  individual administrator identities, and audit logging.
- Make per-file vector replacement transactional and handle deleted notes
  without requiring a full reset.
- Persist database storage and select citation excerpts relevant to the answer.
