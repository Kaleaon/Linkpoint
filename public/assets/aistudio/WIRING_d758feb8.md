# Wiring the hands-off bug-report endpoint into the apps

Complete steps, Dec 4, 2026. Endpoint built and verified in
`~/workspace/bug-report-endpoint/` (see its README for the design).
This document is the app-side wiring: Linkpoint (all shells, via the
shared diagnostics core) and TeleFlip, plus any other app or script.

**The rule this replaces:** no email composer, no Telegram, no
Vercel, no tap-to-send. The app POSTs in the background; the report
lands with Tinker. If the network is down, the report stays in the
on-device queue and goes out on the next flush.

---

## 0. Facts you need before starting

| Thing | Value |
|---|---|
| Public endpoint | `POST https://bug-report-endpoint.kalaeon.workers.dev/report` |
| Health check | `GET https://bug-report-endpoint.kalaeon.workers.dev/health` → `ok` |
| Local collector (LAN / tailnet / on-VM testing) | `POST http://127.0.0.1:18782/report`, systemd service `bug-report-collector` |
| Auth | `Authorization: Bearer <APP_KEY>` on every POST |
| App key (master copy) | `~/workspace/bug-report-endpoint/server/.app-key` (mode 600). **Never paste the value into this doc, a commit message, a chat, or a log.** |
| Report format | One JSON object per POST — BugReport schema v1 (below) |
| Max size | 256 KB per report (server rejects larger with 413) |
| Where reports land | Cloudflare KV namespace `bug-reports` → pulled to `~/workspace/bug-report-endpoint/inbox/` by `worker/pull_reports.py` |

Status codes the sender must handle:

- `200 {"ok":true}` — stored. Drop the report from the queue.
  A repeat of the same report `id` returns `200 {"ok":true,"duplicate":true}`
  — also drop it (idempotent retries are safe by design).
- `401` — bad/missing app key. Keep the report queued; this is a
  config bug, not a network failure. Do not retry in a tight loop.
- `413` — report too large. Truncate `detail` / `logTail` further
  and retry once; if it still fails, drop it and log locally.
- `422` — the server thinks the report still contains a secret
  (password / token / session-key pattern). **Do not retry as-is.**
  Fix the redactor gap that let it through, then resend.
- Network error / `5xx` — keep queued, retry on the next flush trigger.

### BugReport schema v1 (what the apps already build)

From `app.linkpoint.core.diagnostics.BugReport` — note there is **no
`app` field** and `logTail` is a **list of strings**:

```json
{
  "schema": 1,
  "id": "1796413000000-android-1-a1b2c3",
  "epochMs": 1796413000000,
  "platform": "android",
  "appVersion": "2.0.0.84",
  "kind": "CRASH",
  "title": "…",
  "detail": "message + stack trace, redacted",
  "logTail": ["oldest log line", "…", "newest log line"],
  "context": { "grid": "…", "region": "…" }
}
```

`kind` is one of `CRASH` / `ERROR` / `MANUAL`. `platform` is one of
`android` / `windows` / `ios` / `macos` / `linux` (TeleFlip sends
its own platform string). Credentials, session keys, and chat/IM
content must never appear in any field — `ReportRedactor` runs over
every field at capture time, and the server-side 422 check is only
the safety net.

### About the app key shipping in the apps

The key is a **write-only ingest key**: it can only submit reports
to this one endpoint. It unlocks nothing else — not the inbox, not
Cloudflare, not GitHub, not the VM. Because the apps are
open-source, treat the key as public-but-rate-limited: its real
protections are the server-side size cap, the secret-pattern
rejection, id-based dedupe, and **rotation** (step 7). If spam ever
becomes real, the follow-up is per-app keys (one per app, same
procedure) so one can be revoked without touching the others.

---

## 1. Fix the Worker to accept real schema-v1 reports (do this first)

The deployed Worker was written against an ad-hoc test shape
(`app` string field, `logTail` as one string). Real app reports
would fail its validation with 400. Fix `worker/worker.js`:

1. Do **not** require `r.app`. Require `id`, `kind`, and `epochMs`.
   Derive the app name: `r.context?.app || (r.platform ? "Linkpoint" : "unknown")`
   — and have each app set `context["app"]` at capture (step 3.4)
   so reports are attributable.
2. Accept `logTail` as an array of strings (schema v1) **or** a
   plain string (the Python sender). Store the report JSON verbatim
   either way; no transformation needed for KV storage.
3. Keep the existing checks unchanged: Bearer key, 256 KB cap,
   secret-pattern rejection, KV key =
   `<epochMs>-<app>-<kind>-<id>`, duplicate = no overwrite.
4. Redeploy (reads the key from `server/.app-key` itself, prints
   nothing sensitive):

   ```bash
   python3 ~/workspace/bug-report-endpoint/worker/deploy.py
   ```

5. Retest with a **real schema-v1 report** (step 6), not the ad-hoc
   test shape. All of: health 200, no-key 401, good report 200,
   password-containing report 422, same report again 200-duplicate.

---

## 2. Point the shared diagnostics core at the endpoint

Canonical source: linkpoint-base `commonMain`
(`app.linkpoint.core.diagnostics`). The staged copy lives at
`~/workspace/goals/linkpoint-viewer-new-version-continual-development/hidden_files/bug-reporting-core/`.
Land in base first, then mirror to the shells — never edit one
shell's copy directly (repo rule: each model its own repo, base is
canonical), and obey the Studio ↔ GitHub sync gate on every push
(read remote head + tree first; abort on any mismatch).

In `DiagnosticsReporter.kt`:

1. Set the endpoint:

   ```kotlin
   const val DEFAULT_ENDPOINT = "https://bug-report-endpoint.kalaeon.workers.dev/report"
   ```

2. Add the app key as a constructor parameter (it is per-app
   config, not a core constant — shells supply it from their build
   config, step 3.2):

   ```kotlin
   class DiagnosticsReporter(
       private val http: Http,
       val endpoint: String = DEFAULT_ENDPOINT,
       private val appKey: String = "",
       private val platform: String,
       private val appVersion: String,
       private val logBuffer: LogBuffer = LpLog.buffer,
   )
   ```

3. Send the key in `flush()`. The core `Http.post` seam already
   accepts a headers map — no seam change needed:

   ```kotlin
   val ok = try {
       http.post(
           endpoint, next.encodeToByteArray(), "application/json",
           headers = if (appKey.isNotBlank())
               mapOf("Authorization" to "Bearer $appKey") else emptyMap(),
           timeoutMs = FLUSH_TIMEOUT_MS,
       ).ok
   } catch (t: Throwable) { false }
   ```

4. Update the stale comments: the blank-endpoint early return in
   `flush()` stays as a safety valve (blank endpoint or blank key
   in a dev build = queue silently, never crash), but its comment
   and the companion-object doc must stop saying email is the
   primary transport. Email (`BugReportEmail` / `pendingMailtoUris`)
   stays in the code as the manual fallback only.
5. Do **not** change `capture()`, the queue, or the redactor —
   they are already correct and already tested.

## 3. Wire each Linkpoint shell

Same five steps per shell (Android first, then Windows, iOS,
macOS, Linux via the mirror cycle):

1. **Construct one reporter** at app start with the shell's
   `platform` string, its real `appVersion`, the core `Http`
   implementation, and the app key (3.2).
2. **Supply the key from build config, never a source literal in a
   shared file:**
   - Android: `buildConfigField` / a `gradle.properties` value that
     is *not* committed; release CI reads it from its secrets.
   - Windows / Linux: a generated header / config file produced at
     build time, git-ignored.
   - iOS / macOS: an xcconfig value supplied by CI, git-ignored.
   
   For Joe's own test builds a committed value is acceptable *only*
   with the step-0 understanding (write-only, rotatable). The
   default for public repos is build-config injection.
3. **Persist the queue:** on every `capture()` and at clean
   shutdown, write `pendingJson()` to the shell's `bug-reports/`
   directory, one file per report; at launch, read that directory
   back through `restorePending(...)` before anything else.
4. **Set context at capture:** `setContext("app", "Linkpoint")`
   plus the shell's curated context (grid, region, avatar name).
   Never credentials, session keys, or chat content.
5. **Install the crash hook + flush triggers:**
   - Uncaught-exception handler: `capture(CRASH, …)` synchronously,
     persist the queue (3.3), then let the process die. Never flush
     from the dying thread.
   - Flush (background thread / coroutine, never the UI thread):
     at launch *first* (a crashed run's queue goes out before new
     work), right after each capture, after login completes, and
     when connectivity returns.
   - A report leaves the on-disk queue only when `flush()` has
     dropped it from the in-memory queue (i.e. the server said 2xx).

## 4. Update the core tests

In `commonTest/diagnostics/DiagnosticsTest.kt`, with a fake `Http`
seam that records calls:

1. `flush()` POSTs to `DEFAULT_ENDPOINT` with header
   `Authorization: Bearer <key>` and the report JSON as the body.
2. On a fake 200, the report is dropped and the count returned is 1.
3. On a fake 401 / 500 / thrown exception, the report **stays**
   queued and `flush()` returns 0.
4. With a blank endpoint or blank key, `flush()` is a no-op and
   nothing throws.
5. Existing capture/redactor/queue tests must still pass unchanged.
   Run the core test suite the way the Android goal's fixed
   `verify.sh` does — do not invent a new invocation.

## 5. Wire TeleFlip

TeleFlip's report queue was built to the same spec (capture →
redact → persistent on-device queue → flush). Wiring is config +
one header:

1. Set its flush endpoint to
   `https://bug-report-endpoint.kalaeon.workers.dev/report`
   (replace every remaining Vercel reference — TeleFlip uses no
   Vercel in any form, Joe's Dec 4 order).
2. Send the same `Authorization: Bearer <APP_KEY>` header on the
   flush POST; TeleFlip may use its **own** per-app key if step 7
   rotation granularity is wanted — if so, generate it, add it as a
   second accepted key in the Worker and the local collector first.
3. Reports must match schema v1, with `context["app"] = "TeleFlip"`.
   Its plaintext credential/phone logging gap (found by the
   standards pass) must stay closed — nothing goes into a report
   before the redactor has run.
4. Flush triggers: at launch, after a capture, and when the network
   returns. Queued reports survive restarts on-device until a 2xx.
5. Verify with one forced test error on a real build: report
   appears in the VM inbox after a pull (step 6.3).

## 6. Verify end-to-end (every app, in this order)

Use a throwaway key variable — never paste the real key into a
terminal history you share or a file you commit:

```bash
export BUG_REPORT_KEY="$(cat ~/workspace/bug-report-endpoint/server/.app-key)"
```

1. **Contract test with a real schema-v1 report:**

   ```bash
   curl -s https://bug-report-endpoint.kalaeon.workers.dev/health
   curl -s -X POST https://bug-report-endpoint.kalaeon.workers.dev/report \
     -H "Authorization: Bearer $BUG_REPORT_KEY" \
     -H 'Content-Type: application/json' \
     -d '{"schema":1,"id":"wire-test-1","epochMs":1796415000000,
          "platform":"android","appVersion":"0.0.0","kind":"MANUAL",
          "title":"wiring test","detail":"","logTail":["line"],
          "context":{"app":"Linkpoint"}}'
   # expect {"ok":true}; repeat it -> {"ok":true,"duplicate":true}
   # repeat with no Authorization header -> 401
   # repeat with "detail":"password: x" -> 422
   ```

2. **Per-app test:** force a test crash/error in the app, confirm
   (a) a file appears in its on-device `bug-reports/` queue, (b) the
   file disappears after the next flush trigger, (c) no UI, mail
   composer, or external app ever opens.
3. **Pull and confirm arrival:**

   ```bash
   python3 ~/workspace/bug-report-endpoint/worker/pull_reports.py
   ls ~/workspace/bug-report-endpoint/inbox/
   ```

   The report file must be in `inbox/`, byte-identical to what the
   app queued.
4. **Offline test:** airplane-mode the device, force an error,
   confirm the report queues; reconnect, confirm it flushes on the
   connectivity trigger without any user action.

## 7. Key rotation (when needed)

1. Generate the new key on the VM:
   `python3 -c "import secrets; print(secrets.token_urlsafe(32))" > ~/workspace/bug-report-endpoint/server/.app-key`
   (keep mode 600).
2. Redeploy the Worker (`worker/deploy.py` — it reads the new key
   itself) and restart the local collector
   (`bash ~/workspace/bug-report-endpoint/ensure-running.sh`).
3. Update each app's build-config key; ship through the normal
   release path. Old-key reports stop being accepted the moment
   step 2 lands, so do step 3 promptly — queued reports on old
   builds stay queued (never lost) and flush once the updated build
   runs.
4. Re-run the step 6.1 contract test.

## 8. Non-Kotlin apps and scripts

Use `~/workspace/bug-report-endpoint/client/send_log.py` as-is, or
copy its contract into the app's language:

- Config from env `BUG_REPORT_ENDPOINT` / `BUG_REPORT_KEY`, or
  `~/.bug-report.json` (`{"endpoint": "…", "key": "…"}`, mode 600).
- Queue the report JSON on disk **first**, POST gzipped
  (`Content-Encoding: gzip`) with the Bearer header, delete from
  the queue only on 200, retry the whole queue on the next run.
- The sender must never take the calling app down: any failure =
  report stays queued, exit/continue normally.

## 9. Rollback

Set `DEFAULT_ENDPOINT = ""` (or blank the build-config key) and
re-ship: `flush()` becomes a no-op, reports keep queueing on-device,
nothing crashes, and the email fallback (`pendingMailtoUris`) is
still available manually. The Worker and collector can be left
running harmlessly, or stopped with
`systemctl stop bug-report-collector` on the VM and a script
delete in the Cloudflare dashboard.

---

*Endpoint ops live in `~/workspace/bug-report-endpoint/README.md`.
The local collector (port 18782, registered in
`~/workspace/tools/PORTS.md`) mirrors the Worker's validation for
LAN/tailnet testing, so an app build can be pointed at either URL
with the same key and the same report shape.*
