# Page Filesystem Timestamps Design

## Intent & Why

All Pages currently displays `:block/created-at` and `:block/updated-at` from DataScript, which are initialized to the current wall-clock time when a page is indexed. Re-indexing a graph or opening it on a new device resets every page's timestamps to the re-index time, and external edits do not update `:block/updated-at`.

Pages backed by a file on disk should use the filesystem's creation time and modification time instead, so timestamps remain accurate across re-indexes and external edits. Pages without a backing file (e.g., pages created implicitly from `[[references]]` or namespaces) should continue to fall back to the index timestamp.

## Goals & Non-Goals

- **Goals**:
  - Use filesystem creation time (`birthtime`) and modification time (`mtime`) for `:block/created-at` and `:block/updated-at` on pages that have a backing file (Markdown, Org, and Whiteboard EDN).
  - Keep `:file/created-at` and `:file/last-modified-at` populated with normalized integer millisecond timestamps.
  - Keep timestamps accurate on initial graph load, re-index, external file changes (watcher), and in-app file saves.
  - Preserve existing fallback behavior (index time / journal-day fallback) for pages with no backing file.
- **Non-Goals**:
  - Do not write `created-at::` / `updated-at::` properties into Markdown/Org files.
  - Do not change block-level timestamp behavior (`:feature/enable-block-timestamps?`).

## Constraints

- Cross-platform: Electron (Node.js `fs.Stats`), Web (File System Access API `File`), and Mobile (Capacitor `Filesystem.stat`).
- Web and some filesystems (e.g. Linux without `birthtime`, where `birthtimeMs` is `0`) do not provide creation time. When `birthtime` is missing or `<= 0`, `:file/created-at` falls back to `mtime`.
- Timestamps stored in `:block/created-at` and `:block/updated-at` MUST be positive integer milliseconds since Unix epoch (required by `frontend.date/int->local-time-2` via `cljs-time.coerce/from-long`).
- `deps/graph-parser` is an independent subproject with its own tests and `nbb` namespace-load check; it must remain pure (accepting timestamps via options, no direct filesystem I/O).
- Preserve backward compatibility for existing callers of `electron.utils/fs-stat->clj` (keep `:size`, `:mtime`, `:ctime`) and `frontend.db/set-file-last-modified-at!`.

## Approaches

1. **Propagate filesystem timestamps into DataScript page entities during parse, watch, and save (Selected)**
   - Extract normalized `created-at` and `last-modified-at` ms timestamps in the FS/loader layer, pass them into `graph-parser/parse-file` so the file's page entity gets `:block/created-at` / `:block/updated-at` directly, and sync them on watcher events and file writes.
   - *Trade-off*: Touches both `deps/graph-parser` and `src/main/frontend` (plus `src/electron`), but keeps All Pages display, All Pages sorting, Query Tables, and Datalog queries completely consistent.
2. **UI-only lookup in All Pages (Rejected)**
   - Read `:file/created-at` / `:file/last-modified-at` only inside `frontend.components.page/all-pages`.
   - *Why rejected*: Sorting, Query Tables (`query_table.cljs`), macros, and Datalog queries all read `:block/created-at` / `:block/updated-at`, so UI-only rendering would cause inconsistent timestamps across the app.

## Design

1. **Timestamp normalization helper**:
   - Normalize `js/Date`, positive numbers (`mtimeMs` / `birthtimeMs`), or `nil` into integer milliseconds (`pos?` check so `0` / invalid dates become `nil`).
   - Compute `created-at` as `(or (normalize-ts birthtime) (normalize-ts mtime))` and `last-modified-at` as `(normalize-ts mtime)`.
2. **Filesystem & loader layer**:
   - `src/electron/electron/utils.cljs` (`fs-stat->clj`): add `:mtimeMs`, `:birthtime`, `:birthtimeMs` alongside existing `:size`, `:mtime`, `:ctime`.
   - `src/main/frontend/handler/web/nfs.cljs` (`->db-files`): extract normalized `:file/created-at` and `:file/last-modified-at` for Electron, Web (NFS), and Mobile (Capacitor).
3. **Graph parser (`deps/graph-parser`)**:
   - `logseq.graph-parser/parse-file`: accept optional `:file/created-at` and `:file/last-modified-at` in `options`, store them on the file entity tx, and forward them into `extract-options`.
   - `logseq.graph-parser.extract/build-page-map` & `extract-whiteboard-edn`: when `:file/created-at` / `:file/last-modified-at` are present, set `:block/created-at` / `:block/updated-at` on the file's own page map (even if the page entity already existed in DB from an earlier reference or prior parse). Ref-only pages and namespace-only pages without files keep existing index-time behavior.
4. **App parse, watch, and save integration**:
   - `src/main/frontend/handler/repo.cljs` (`parse-and-load-file!`), `src/main/frontend/handler/file.cljs` (`alter-file`), and `src/main/frontend/handler/common/file.cljs` (`reset-file!`): forward `:file/created-at` and `:file/last-modified-at` to `graph-parser/parse-file`.
   - `src/main/frontend/fs/watcher_handler.cljs`: pass normalized `:file/created-at` and `:file/last-modified-at` from `stat` into `handle-add-and-change!` -> `alter-file` (also properly await `fs/stat` in `preload-graph-homepage-files!`).
   - `src/main/frontend/db/model.cljs` & `src/main/frontend/db.cljs`: add `set-file-timestamps!` (updating file `:file/created-at` / `:file/last-modified-at` and, if the file has a page, syncing `:block/created-at` / `:block/updated-at`). Call it on Electron (`fs/node.cljs`), Web (`fs/nfs.cljs`), and Mobile (`fs/capacitor_fs.cljs`) file writes.
