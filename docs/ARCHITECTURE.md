# Architecture

## Modules

| File | Responsibility |
| --- | --- |
| app.py | English UI, seller connection, background job queue, feed sorting/paging, test actions, CLI modes |
| runtime.py | Settings, per-seller paths, task registration, collection orchestration, persistent test reviews |
| sources.py | Seller resolution, catalog/review pagination, Discourse post retrieval and complete snapshots |
| transport.py | Restricted HTTPS requests, retries, rate-limit cooldowns and structural error reports |
| collector.py | Source-by-source collection and transactional event/checkpoint updates |
| storage.py | SQLite schema, durable events, confirmations, backups and legacy import helpers |
| authors.py | Seller identity comparison and own-message suppression |
| notifications.py / toast.ps1 | Batched Windows notifications, delivery records and error-alert throttling |
| review_reminder.py | Persistent event windows/Windows alerts, configurable recurrence and explicit acknowledgement |
| windows_shell.py | Native tray window, reopen signaling, menu and Explorer restart recovery |
| appearance.py / fab-watch.* | Theme and bundled PNG/ICO resources |
| repairs.py | Incident grouping, local diagnostic files, optional Codex diagnostic subprocess |
| issue_reports.py | Opt-in public issue reporting from an allowlist of structural fields |
| Setup.cs / build.ps1 | Per-user installation, archive-backed fresh start, rollback, shortcuts and packaging |

## Processes and state

The UI is a single instance guarded by window.lock. Network work runs in a worker
thread; Tk updates stay on the UI thread. The native tray queues actions into Tk.
Closing the UI hides it; exiting the interface does not stop scheduled checks.

Task Scheduler runs `--scheduled` for collection, `--reminder` for real reviews,
and `--test-reminder` for local test reviews. Task names are `FabWatch-Check`,
`FabWatch-Reviews` and `FabWatch-TestReviews`. Tasks use the signed-in user's session
so notifications can be displayed. A Run registry entry starts `--tray` at sign-in.
The default collector interval is 60 minutes; review/test tasks repeat every 10.

Production data lives under `%LOCALAPPDATA%\FabWatch`:

- settings.json: connected seller, interval, schedule anchor, optional diagnostic CLI.
- profiles/<seller-id-hash>/monitor.sqlite: independent seller catalogs and checkpoints.
- test-reviews/monitor.sqlite: only local synthetic review tests.
- backups/: profiles archived by explicit fresh setup.
- app/, FabWatchSetup.exe: installed binaries and retained uninstaller.
- logs and incidents: local diagnostic output; never part of a release payload.

SQLite schema version is currently 1. Tables: meta, products, sources, events,
deliveries, incidents. Toast-pending means accepted IS NULL, silent=0, resolved IS NULL.
Reminder-pending additionally includes comments with no confirmed_by_user_at,
even when accepted has a legacy OS receipt; silent/resolved/own events are excluded.
Review confirmation writes accepted and confirmed_by_user_at. Silent history and
seller-authored records never open reminder windows. last_review_notice stores the
event ID and Unix display time; X hides the window without changing acknowledgement.

## Collection contract

Resolve a pasted seller URL, fetch its whole catalog, then fetch listing details,
all written reviews and available linked discussion posts. Stable IDs identify
events; seen IDs and known review records accumulate. Partial failures retain the
last successful source state. New products are picked up on subsequent checks.
Historical timestamps are compared to tracking_started_at for silent backfill.

Events follow per-kind notification policies. OS delivery is recorded separately
from explicit human acknowledgement. Local tests exercise the same reminder path
through a separate database/task, without a Fab request.

Source-error alert streaks are keyed by check stage and source URL, then stored
in SQLite. A check contributes at most one failure per source. The existing
five-minute Engine task also services pending Fab retries under the same job
lock. It only collects the seller when a retry deadline exists and is due.
Confirmed failures feed the opt-in GitHub reporter through its existing allowlist.

## Installer contract

build.ps1 compiles an onedir app, then appends a compressed payload, length, SHA-256
and FABWZIP1 marker to the C# installer. Integrity checks detect corruption; they do
not authenticate a publisher. Releases are unsigned. Updates are downloaded from GitHub with digest verification
or selected from local setup files. Setup validates extraction paths, stages files, switches the app
directory and restores the previous directory on failure. It explicitly assigns
icons to Start/desktop shortcuts and notification registration.

An ordinary update preserves data. Interactive setup detects existing settings and
offers keep/fresh/cancel. `/silent` preserves unless `/fresh` is also supplied.
Fresh mode archives settings, profiles and test-reviews; uninstall retains data.

## Startup preference (1.2.2)

`auto_check_after_launch` is a validated boolean defaulting to true for new and
legacy settings. The UI checkbox saves it and re-registers the collector task
without resetting the existing schedule anchor. Only FabWatch-Check loses its
LogonTrigger and StartWhenAvailable catch-up when disabled. Review/test reminders
and the tray sign-in entry remain independent. Existing recent-run deduplication
still applies to the collector. A connected seller is required for collection.

Opening the desktop window, including reopening it from the tray, runs a seller
check when the startup preference is on and no check has started in the past
minute. The same worker checks due Engine sources. The global collection lock
prevents duplicate jobs when the window opens during a scheduled check.

In 1.2.3 both Test buttons enqueue persistent synthetic events into test-reviews.
The compatibility names confirm_review, awaiting_review and FabWatch-Reviews now
cover comments too. Existing OS receipt timestamps are preserved for audit.

## Engine and notification scheduler (1.3.0)

Engine polling uses a 5-minute Windows task to honor each enabled type's check
interval, so checks can be delayed by up to a worker tick while signed in. It
follows category pages ordered by creation until the checkpoint overlap is
covered (initial baseline: one year). Numeric high-water versions prevent old
bumped topics from alerting. New Preview builds require a versioned announcement
title; changes only inside an existing topic are not new announcements.

The reminder process reloads preferences every tick and routes all enabled pending
events to popout/Windows/none. Delivery times are persisted by event and channel;
OS acceptance does not acknowledge events. Snooze deadlines override repeat timing.
Rating/error events now use this scheduler too. Legacy delivery records remain
for audit. Popup timers use a controlled clock in tests, not wall-clock waiting.

## Public app updates (1.3.1)

updates.py checks the fixed public GitHub repository independently of collection.
The main/tray UI checks daily while running; errors remain errors, not up-to-date
claims. Downloading rechecks metadata, restricts HTTPS redirect hosts, enforces
size bounds and verifies the GitHub SHA-256 digest. Only an explicit user action
executes setup. update-state.json caches availability; it contains no seller data.

## Popout queue and source extension (1.4.0)

The seller and Engine reminder tasks enter the same worker and take the same
lock. It reads the active seller and Engine databases, sorts due popouts by
detection time, and records delivery for each item when its card is shown.
Synthetic tests retain a separate worker, database and lock. Closing a window
does not acknowledge any item. The tray and Activity views derive unread
counts from persisted event state, including snoozed events.

Feed new source adapters into the same state and delivery model. The forum
collector fetches a complete snapshot, maps new posts to stable event IDs and
payloads, and calls `Store.commit_source_batch()` to save the events and
checkpoint in one transaction. The next adapter should own its fetch and
normalization, supply a scope/stage for its checkpoint, and register its
event types before exposing them in the feed and notification policies.

An authenticated sales or mail connector will need its own opt-in account
setup and credential/session storage. Keep browser cookies and API credentials
outside the public fetcher and event database. An embedded browser may handle
sign-in after the source interface, privileges and session isolation have been
decided. No authenticated connector or browser runtime is bundled in 1.4.0.
