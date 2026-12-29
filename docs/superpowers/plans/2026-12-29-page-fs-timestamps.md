# Page Filesystem Timestamps Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Use filesystem creation time (`birthtime`) and modification time (`mtime`) for `:block/created-at` and `:block/updated-at` on file-backed pages, falling back to index timestamps for pages without a backing file.

**Architecture:** Normalize OS/browser/mobile file stats into integer millisecond `:file/created-at` and `:file/last-modified-at` values at the FS boundary, pass them through the parse pipeline into `deps/graph-parser` so file-backed page entities receive filesystem timestamps directly in DataScript, and sync them on watcher events and in-app file saves.

**Tech Stack:** ClojureScript (`shadow-cljs`), DataScript, Promesa, Electron (Node `fs.statSync`), Web File System Access API, Capacitor Filesystem, `cljs.test`, `clj-kondo`, Babashka (`bb`).

**Spec:** `docs/superpowers/specs/2026-12-29-page-fs-timestamps-design.md`

## Global Constraints

- Stored `:block/created-at`, `:block/updated-at`, `:file/created-at`, and `:file/last-modified-at` values must be positive integer milliseconds since Unix epoch (compatible with `frontend.date/int->local-time-2`).
- When `birthtime` is missing, invalid, or `<= 0` (Web `File`, Capacitor, or Linux filesystems without `birthtime`), `:file/created-at` falls back to `mtime`.
- Pages without a backing file (ref-only pages, namespace-only pages) must retain existing index-time fallback behavior.
- `deps/graph-parser` must remain pure (no filesystem I/O) and pass its own `pnpm test`, `bb test:load-all-namespaces-with-nbb .`, and `clj-kondo`.
- Preserve backward compatibility for existing keys of `electron.utils/fs-stat->clj` (`:size`, `:mtime`, `:ctime`) and `frontend.db/set-file-last-modified-at!`.
- Follow `.clj-kondo/config.edn` consistent aliases and add docstrings to any new `src/main` namespace.

## Review Focus

1. **Page referenced before its file is parsed:** A journal or other page references `[[Foo]]` (creating `Foo` with index time) before `pages/foo.md` is parsed — parsing `pages/foo.md` must overwrite `Foo`'s `:block/created-at` and `:block/updated-at` with the file's timestamps.
2. **Unsupported `birthtime` (`0` / `Date(0)` / absent):** Linux filesystems returning `birthtimeMs = 0` or Web `File` objects without `birthtime` must fall back to `mtime`, never `1970-01-01`.
3. **Float ms and `js/Date` inputs from Node `fs.Stats`:** Fractional `mtimeMs`/`birthtimeMs` and `js/Date` instances must both normalize cleanly to integer milliseconds.
4. **External edits via file watcher:** External modification of an existing page file must pass `stat` timestamps through `alter-file` so `:block/updated-at` updates to the new `mtime` and `:block/created-at` reflects `birthtime`.
5. **Pages without a backing file:** Ref-only and namespace-only pages created during parsing must still get non-nil index-time `:block/created-at` and `:block/updated-at`.

---

### Task 1: Propagate file timestamps in `deps/graph-parser`

**Files:**
- Modify: `deps/graph-parser/src/logseq/graph_parser.cljs:71-131`
- Modify: `deps/graph-parser/src/logseq/graph_parser/extract.cljc:105-129,248-280`
- Test: `deps/graph-parser/test/logseq/graph_parser/extract_test.cljs`

**Interfaces:**
- Consumes: none (standalone subproject).
- Produces:
  - `logseq.graph-parser/parse-file` accepts optional `:file/created-at` (positive int ms) and `:file/last-modified-at` (positive int ms) in `options`.
  - `logseq.graph-parser.extract/extract` and `extract-whiteboard-edn` accept `:file/created-at` and `:file/last-modified-at` in `options`, setting `:block/created-at` and `:block/updated-at` on the file's own page map.

- [ ] **Step 1: Write failing tests in `deps/graph-parser/test/logseq/graph_parser/extract_test.cljs`**

Add tests covering:
- `extract-page-uses-file-timestamps`: calling `(extract/extract "pages/foo.md" "- hello [[Bar]]" {:file/created-at 1700000000000 :file/last-modified-at 1700000500000})` sets `:block/created-at 1700000000000` and `:block/updated-at 1700000500000` on `"foo"`, while ref-only page `"bar"` still gets non-nil index timestamps (not `1700000000000`).
- `extract-page-overrides-existing-ref-page-timestamps`: when `db` already contains page `"foo"` with `:block/created-at 1800000000000` and `:block/updated-at 1800000000000`, calling `extract/extract` for `"pages/foo.md"` with `:file/created-at 1700000000000 :file/last-modified-at 1700000500000` returns `"foo"` with `:block/created-at 1700000000000` and `:block/updated-at 1700000500000`.
- `extract-whiteboard-uses-file-timestamps`: calling `extract/extract-whiteboard-edn` with `:file/created-at` and `:file/last-modified-at` sets `:block/created-at` and `:block/updated-at` on the whiteboard page.
- `parse-file-sets-file-and-page-timestamps`: calling `graph-parser/parse-file` with `:file/created-at 1700000000000 :file/last-modified-at 1700000500000` writes both `:file/created-at` / `:file/last-modified-at` on the file entity and `:block/created-at` / `:block/updated-at` on the page entity; when omitted, `:file/created-at` still falls back to current time on `new?`.

- [ ] **Step 2: Run `deps/graph-parser` tests to verify failure**

Run: `pnpm --dir deps/graph-parser test`
Expected: FAIL on the new timestamp assertions.

- [ ] **Step 3: Implement file timestamp propagation in `extract.cljc` and `graph_parser.cljs`**

In `deps/graph-parser/src/logseq/graph_parser/extract.cljc`:
- In `build-page-map`, destructure `:file/keys [created-at last-modified-at]` from the options map; when `(and (integer? created-at) (pos? created-at))`, `assoc :block/created-at created-at` on `page-m`; when `(and (integer? last-modified-at) (pos? last-modified-at))`, `assoc :block/updated-at last-modified-at` on `page-m`.
- In `extract-whiteboard-edn`, destructure `:file/keys [created-at last-modified-at]` from options and apply the same `cond->` to `page-block`.

In `deps/graph-parser/src/logseq/graph_parser.cljs`:
- In `parse-file`, destructure `:file/keys [created-at last-modified-at]` from `options`.
- Forward them into `extract-options'` (when non-nil).
- On the file entity tx map `{:file/path file :file/content content}`, attach `:file/created-at` (using `created-at` if positive int, else `(date-time-util/time-ms)` when `new?`) and `:file/last-modified-at` (when `last-modified-at` is positive int).

- [ ] **Step 4: Run `deps/graph-parser` tests and checks**

Run:
```bash
pnpm --dir deps/graph-parser test
(cd deps/graph-parser && bb test:load-all-namespaces-with-nbb .)
clojure -M:clj-kondo --lint deps/graph-parser/src/logseq/graph_parser.cljs deps/graph-parser/src/logseq/graph_parser/extract.cljc deps/graph-parser/test/logseq/graph_parser/extract_test.cljs
```
Expected: All tests pass, nbb load succeeds, 0 kondo errors.

- [ ] **Step 5: Commit**

```bash
git add deps/graph-parser/src/logseq/graph_parser.cljs deps/graph-parser/src/logseq/graph_parser/extract.cljc deps/graph-parser/test/logseq/graph_parser/extract_test.cljs
git commit -m "feat(graph-parser): propagate file timestamps to page entities"
```

---

### Task 2: Add timestamp normalization utility and Electron `birthtime` stat fields

**Files:**
- Create: `src/main/frontend/fs/timestamp.cljs`
- Modify: `src/electron/electron/utils.cljs:284-290`
- Test: `src/test/frontend/fs/timestamp_test.cljs`

**Interfaces:**
- Consumes: none.
- Produces:
  - `frontend.fs.timestamp/normalize-timestamp [v]` -> positive integer ms or `nil`.
  - `frontend.fs.timestamp/stat->timestamps [stat]` -> `{:file/created-at <int-or-nil> :file/last-modified-at <int-or-nil>}` (accepts CLJS map or JS object; falls back `:file/created-at` to `:file/last-modified-at` when `birthtime` is missing or `<= 0`).
  - `electron.utils/fs-stat->clj [path]` -> `{:size :mtime :mtimeMs :ctime :birthtime :birthtimeMs}`.

- [ ] **Step 1: Write failing unit tests in `src/test/frontend/fs/timestamp_test.cljs`**

Test `normalize-timestamp` and `stat->timestamps` for:
- Positive integer ms, float ms (`1700000000123.7` -> `1700000000123`), valid `js/Date`.
- Invalid / unsupported values: `nil`, `0`, `-1`, `js/NaN`, `(js/Date. 0)`, `(js/Date. "invalid")`, strings -> `nil`.
- Electron CLJS stat map with `:birthtimeMs` and `:mtimeMs` (and with `:birthtime` / `:mtime` `js/Date` objects).
- Linux stat map where `:birthtimeMs` is `0` -> `:file/created-at` falls back to `:file/last-modified-at`.
- Web/Capacitor stat map or JS object with only `:mtime` or `lastModified` -> both `:file/created-at` and `:file/last-modified-at` equal normalized `mtime`.
- `nil` stat -> `{:file/created-at nil :file/last-modified-at nil}`.

- [ ] **Step 2: Run test to verify failure**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.fs.timestamp-test`
Expected: FAIL (namespace not found).

- [ ] **Step 3: Implement `src/main/frontend/fs/timestamp.cljs` and update `src/electron/electron/utils.cljs`**

- Create `src/main/frontend/fs/timestamp.cljs` with namespace docstring, `normalize-timestamp`, and `stat->timestamps`.
- Update `fs-stat->clj` in `src/electron/electron/utils.cljs` to include `:mtimeMs (.-mtimeMs stat)`, `:birthtime (.-birthtime stat)`, and `:birthtimeMs (.-birthtimeMs stat)` while preserving `:size`, `:mtime`, `:ctime`.

- [ ] **Step 4: Run test and kondo**

Run:
```bash
clojure -M:test compile test && node static/tests.js -r frontend.fs.timestamp-test
clojure -M:clj-kondo --lint src/main/frontend/fs/timestamp.cljs src/test/frontend/fs/timestamp_test.cljs src/electron/electron/utils.cljs
```
Expected: PASS, 0 kondo errors.

- [ ] **Step 5: Commit**

```bash
git add src/main/frontend/fs/timestamp.cljs src/test/frontend/fs/timestamp_test.cljs src/electron/electron/utils.cljs
git commit -m "feat(fs): add timestamp normalization helper and Electron birthtime stat fields"
```

---

### Task 3: Wire filesystem timestamps through loader, parse pipeline, and DB sync

**Files:**
- Modify: `src/main/frontend/handler/web/nfs.cljs:47-83`
- Modify: `src/main/frontend/handler/repo.cljs:133-155`
- Modify: `src/main/frontend/handler/file.cljs:159-195`
- Modify: `src/main/frontend/handler/common/file.cljs:95-117`
- Modify: `src/main/frontend/db/model.cljs:216-232`
- Modify: `src/main/frontend/db.cljs:45-60`
- Test: `src/test/frontend/handler/page_timestamps_test.cljs`

**Interfaces:**
- Consumes:
  - `frontend.fs.timestamp/stat->timestamps` (Task 2)
  - `frontend.fs.timestamp/normalize-timestamp` (Task 2)
  - `logseq.graph-parser/parse-file` `:file/created-at` & `:file/last-modified-at` options (Task 1)
- Produces:
  - `frontend.db/set-file-timestamps! [repo path created-at last-modified-at]` — updates `:file/created-at` / `:file/last-modified-at` on the file entity and syncs `:block/created-at` / `:block/updated-at` on the page entity associated with `path` (if any).
  - `frontend.handler.file/alter-file` and `frontend.handler.common.file/reset-file!` accept `:file/created-at` and `:file/last-modified-at` in options and forward them to `graph-parser/parse-file`.

- [ ] **Step 1: Write failing tests in `src/test/frontend/handler/page_timestamps_test.cljs`**

Test:
- Loading files via `repo-handler/parse-files-and-load-to-db!` with `:file/created-at` and `:file/last-modified-at` sets `:block/created-at` and `:block/updated-at` on the file-backed page, even when another file parsed earlier referenced it as `[[Target]]`; ref-only pages keep non-nil index timestamps.
- `db/set-file-timestamps!` updates both file entity (`:file/created-at`, `:file/last-modified-at`) and its page entity (`:block/created-at`, `:block/updated-at`) using normalized integer ms, and handles files without a page entity safely.

- [ ] **Step 2: Run test to verify failure**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.handler.page-timestamps-test`
Expected: FAIL.

- [ ] **Step 3: Implement loader, parse pipeline, and `db/set-file-timestamps!`**

- `src/main/frontend/handler/web/nfs.cljs` (`->db-files`): use `fs-ts/stat->timestamps` for Electron (`stat`), Mobile (`{:mtime mtime :ctime ctime}`), and Web NFS (`{:mtime mtime}`) to attach `:file/created-at` and `:file/last-modified-at`.
- `src/main/frontend/handler/repo.cljs` (`parse-and-load-file!`): forward `(:file/created-at file)` and `(:file/last-modified-at file)` into `file-handler/alter-file` options when non-nil.
- `src/main/frontend/handler/file.cljs` (`alter-file`): destructure `:file/keys [created-at last-modified-at]` and forward them to `file-common-handler/reset-file!`.
- `src/main/frontend/handler/common/file.cljs` (`reset-file!`): ensure `:file/created-at` and `:file/last-modified-at` in `options` are preserved through to `graph-parser/parse-file`.
- `src/main/frontend/db/model.cljs` & `src/main/frontend/db.cljs`: add `set-file-timestamps! [repo path created-at last-modified-at]` (normalizing via `fs-ts/normalize-timestamp`, transacting `:file/created-at` / `:file/last-modified-at` on the file entity and, when `get-file-page-id` finds a page, updating `:block/updated-at` when `last-modified-at` is non-nil, and setting `:block/created-at` when `created-at` is non-nil or falling back to `last-modified-at` if the page currently has no `:block/created-at`, with `{:skip-refresh? true}`). Export `set-file-timestamps!` from `frontend.db`.

- [ ] **Step 4: Run tests and kondo**

Run:
```bash
clojure -M:test compile test && node static/tests.js -r frontend.handler.page-timestamps-test
clojure -M:clj-kondo --lint src/main/frontend/handler/web/nfs.cljs src/main/frontend/handler/repo.cljs src/main/frontend/handler/file.cljs src/main/frontend/handler/common/file.cljs src/main/frontend/db/model.cljs src/main/frontend/db.cljs src/test/frontend/handler/page_timestamps_test.cljs
```
Expected: PASS, 0 kondo errors.

- [ ] **Step 5: Commit**

```bash
git add src/main/frontend/handler/web/nfs.cljs src/main/frontend/handler/repo.cljs src/main/frontend/handler/file.cljs src/main/frontend/handler/common/file.cljs src/main/frontend/db/model.cljs src/main/frontend/db.cljs src/test/frontend/handler/page_timestamps_test.cljs
git commit -m "feat(db): wire filesystem timestamps through loader, parser, and DB sync"
```

---

### Task 4: Sync filesystem timestamps on watcher events and in-app file writes

**Files:**
- Modify: `src/main/frontend/fs/watcher_handler.cljs:46-110,170-197`
- Modify: `src/main/frontend/fs/node.cljs:52-63`
- Modify: `src/main/frontend/fs/nfs.cljs:40-55`
- Modify: `src/main/frontend/fs/capacitor_fs.cljs:245-260`
- Test: `src/test/frontend/fs/watcher_handler_test.cljs`

**Interfaces:**
- Consumes:
  - `frontend.fs.timestamp/stat->timestamps` (Task 2)
  - `frontend.db/set-file-timestamps!` (Task 3)
  - `frontend.handler.file/alter-file` `:file/created-at` / `:file/last-modified-at` options (Task 3)
- Produces: end-to-end filesystem timestamp sync for external edits and in-app saves.

- [ ] **Step 1: Write failing test in `src/test/frontend/fs/watcher_handler_test.cljs`**

Add `handle-changed-passes-file-timestamps-to-alter-file`:
- Call `watcher-handler/handle-changed!` with `"change"` and `:stat {:birthtimeMs 1700000000000 :mtimeMs 1700000900000}`.
- Assert `file-handler/alter-file` receives `:file/created-at 1700000000000` and `:file/last-modified-at 1700000900000` in its options map.
- Assert `db/set-file-timestamps!` is called with `1700000000000` and `1700000900000`.

- [ ] **Step 2: Run test to verify failure**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.fs.watcher-handler-test`
Expected: FAIL.

- [ ] **Step 3: Update watcher handler and FS write implementations**

- `src/main/frontend/fs/watcher_handler.cljs`:
  - In `handle-changed!`, extract `{:file/keys [created-at last-modified-at]}` from `stat` using `fs-ts/stat->timestamps`.
  - Update `handle-add-and-change!` to accept `stat` (or `created-at` & `last-modified-at`), pass `:file/created-at` and `:file/last-modified-at` to `file-handler/alter-file`, and call `(db/set-file-timestamps! repo path created-at last-modified-at)` (keeping `db/set-file-last-modified-at!` call or replacing cleanly; update existing test stub in `watcher_handler_test.cljs` if needed).
  - In `preload-graph-homepage-files!`, properly `p/let` `file-stat (when file-exists? (fs/stat repo-dir file-rpath))` and pass it into `handle-add-and-change!`.
- `src/main/frontend/fs/node.cljs`: in `write-file-impl!`, extract timestamps from `result` via `fs-ts/stat->timestamps` and call `(db/set-file-timestamps! repo rpath created-at last-modified-at)`.
- `src/main/frontend/fs/nfs.cljs`: after writing file, call `(db/set-file-timestamps! repo path last-modified last-modified)` (since Web `File` has no `birthtime`, `created-at` falls back only when nil or via `set-file-timestamps!`; preserve existing page `:block/created-at` if `created-at` is nil!).
  - Note: in `db/set-file-timestamps!`, when `created-at` is passed from a write on a platform without `birthtime` (Web/Capacitor), pass `nil` for `created-at` if the file already existed so we don't overwrite an existing `:block/created-at` with `mtime`!
- `src/main/frontend/fs/capacitor_fs.cljs`: in `write-file-impl!`, pass `nil` for `created-at` (or `:ctime` if new) and `mtime` for `last-modified-at` to `db/set-file-timestamps!`.

- [ ] **Step 4: Run tests and full verification**

Run:
```bash
pnpm test
bb dev:lint
pnpm --dir deps/graph-parser test
(cd deps/graph-parser && bb test:load-all-namespaces-with-nbb .)
```
Expected: All unit tests and linters pass with 0 errors.

- [ ] **Step 5: Commit**

```bash
git add src/main/frontend/fs/watcher_handler.cljs src/main/frontend/fs/node.cljs src/main/frontend/fs/nfs.cljs src/main/frontend/fs/capacitor_fs.cljs src/test/frontend/fs/watcher_handler_test.cljs
git commit -m "feat(fs): sync filesystem timestamps on watcher events and file writes"
```
