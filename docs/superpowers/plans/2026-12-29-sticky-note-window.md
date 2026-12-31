# Sticky Note Window (浮窗编辑) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a Flomo-style floating Sticky Note editor window in Logseq OG desktop (Electron) that provides the full native editor experience locked to a single page, with "Open in App", "Always on Top", and "Close" controls.

**Architecture:** Spawn a dedicated lightweight Electron `BrowserWindow` loading `MAIN_WINDOW_ENTRY` with URL query params (`?sticky-note=1&repo=<encoded>&page=<encoded>`). On boot, the renderer detects sticky-note mode, renders a minimal draggable top bar + focused page editor (hiding sidebars, backlinks, and nav chrome), locks routing/links/navigation shortcuts to the target page, and coordinates pin/open-in-app/deduplication/rename with Electron main via existing `doAction` IPC.

**Tech Stack:** ClojureScript (`shadow-cljs`), Rum (React 17), DataScript, Electron (`BrowserWindow`, `ipcMain`), Reitit, CSS, Node test / CLJS unit tests (`pnpm test`, `bb dev:lint`, `pnpm style:lint`).

**Spec:** `docs/superpowers/specs/2026-12-29-sticky-note-window-design.md`

## Global Constraints

- Electron desktop only: entry points and sticky-note window actions are active only when `(util/electron?)` is true.
- Entry point copy: English `"Open as Sticky Note"` (`:page/open-as-sticky-note`), Simplified Chinese `"打开浮窗"` (`src/resources/dicts/zh-cn.edn`).
- Sticky note header has exactly three controls: Open in App (`在应用内打开`), Always on Top (`窗口置顶` / `取消置顶`, default off), Close (`关闭`).
- Clicking "Open in App" focuses/shows a non-sticky window on the same graph, navigates it to the page, and closes the sticky note window.
- Clicking internal links (`[[page]]`, `#tag`, `((block-ref))`, block bullet zoom-in, `Shift+Click`) must never navigate or open a sidebar; external `http(s)://` / `mailto:` links continue opening in the OS browser.
- Sticky note windows boot the standard `LSPluginCore` runtime (same as `New Window`), hide plugin page header slots (`page-head-actions-slotted`, `pagebar`), and must never overwrite `electron-window-state` or `localStorage` sidebar/repo preferences.
- Follow `AGENTS.md`: consistent namespace aliases (`.clj-kondo/config.edn`), vars under 100 lines (`bb lint:large-vars`), docstrings on new `src/main` namespaces outside `frontend.components`, clean `bb dev:lint` and `pnpm style:lint`.

## Review Focus

1. **Page names with special characters (`/`, `?`, `#`, `&`, spaces, CJK, `%`)**: URL encoding/decoding in `build-sticky-note-url` and `parse-sticky-note-params` must round-trip without truncation or double-decoding — pinned by tests in Task 1 and Task 3.
2. **Case-insensitive / alias / journal page name matching in route lock & deduplication**: Opening `"My Page"` or `"my page"` must match the same sticky-note registry key and pass `sticky-note-allowed-route?` without causing an infinite redirect loop — pinned by tests in Task 1, Task 2, and Task 3.
3. **Browser history / initial `/` hash boot in sticky-note mode**: When a sticky-note window boots at `#/` before redirecting or receives a history `back`/`forward` popstate, `set-route-match!` must redirect to the locked page rather than rendering `:home` — pinned by tests in Task 2.
4. **Main window closed or hidden when clicking "Open in App"**: If the user closed/hid the main window on macOS (or closed the graph's main window) while a sticky note is open, `:stickyNoteOpenInApp` must restore/focus an existing non-sticky window or open a new main window on that graph and navigate it to the page — pinned by tests in Task 3.
5. **Closing a sticky note while actively editing a block**: Clicking Close must flush/blur the active editor block before closing so the last keystrokes are persisted to disk and synced to the main window — pinned by tests in Task 1 / verified in Task 4.

## File Structure

- **Create**:
  - `src/main/frontend/sticky_note.cljs` — URL param parsing, route/shortcut lock predicates, and sticky-note IPC client actions (open, open-in-app, pin toggle, close with edit flush, rename notify).
  - `src/main/frontend/components/sticky_note.cljs` — Draggable `sticky-note-header` Rum component with the 3 controls.
  - `src/main/frontend/components/sticky_note.css` — `.ls-sticky-note` layout, drag-region, pin active state, and non-navigable link cursor styles.
  - `src/test/frontend/sticky_note_test.cljs` — Unit tests for URL parsing, route lock, shortcut filtering, and state/sidebar guards.
- **Modify**:
  - `src/main/frontend/state.cljs` — Sticky-note initial state (without clobbering `localStorage`), getters/setters, and sidebar no-op guards.
  - `src/main/frontend/handler/route.cljs` — Route lock in `redirect!` / `set-route-match!` and `redirect-to-sticky-note-page!`.
  - `src/main/frontend/handler/repo.cljs` — Navigate to locked page on `graph-ready!` in sticky-note mode.
  - `src/main/frontend/handler/page.cljs` — Sync locked page name + Electron registry when renaming the locked page inside a sticky note.
  - `src/main/frontend/components/block.cljs` — Suppress navigation/sidebar open in `open-page-ref`, `block-reference`, and `bullet-on-click` in sticky-note mode.
  - `src/main/frontend/modules/shortcut/core.cljs` — Suppress blocked navigation/sidebar shortcuts in sticky-note mode.
  - `src/main/frontend/components/container.cljs` — Sticky-note shell mode (`:ls-sticky-note`, `sticky-note-header`, hide sidebars/window-controls/help-button).
  - `src/main/frontend/components/page.cljs` — Hide references, queries, hierarchy, tagged pages, and plugin pagebar slots in sticky-note mode.
  - `src/main/frontend/components/page_menu.cljs` — Add `Open as Sticky Note` item for Electron non-whiteboard/non-block pages.
  - `src/main/frontend/components/header.cljs` — Add `Open as Sticky Note` item on `:home` Journals feed (targeting today's journal).
  - `src/resources/dicts/en.edn` & `src/resources/dicts/zh-cn.edn` — Localization keys.
  - `src/electron/electron/state.cljs` — Sticky-note window registry, deduplication key helpers, non-sticky window query, and cleanup on close.
  - `src/electron/electron/window.cljs` — `build-sticky-note-url`, `create-sticky-note-window!`, `get-graph-main-windows`.
  - `src/electron/electron/handler.cljs` — IPC handlers `:openStickyNoteWindow`, `:stickyNoteSetAlwaysOnTop`, `:stickyNoteOpenInApp`, `:stickyNoteUpdatePageName`, and `:theme-loaded` guard.
  - `src/electron/electron/core.cljs` — Exclude sticky-note windows from `multiple-windows?` in `handle-main-window-close!`.
  - `src/test/frontend/handler/route_test.cljs` — Tests for sticky-note route locking & rename redirect.

---

### Task 1: Sticky Note State, URL Parsing & Frontend Helpers

**Files:**
- Create: `src/main/frontend/sticky_note.cljs`
- Modify: `src/main/frontend/state.cljs`
- Test: `src/test/frontend/sticky_note_test.cljs`

**Interfaces:**
- Consumes: `electron.ipc/ipc`, `frontend.util/page-name-sanity-lc`, `frontend.util/electron?`, `frontend.storage/get`
- Produces:
  - `frontend.sticky-note/parse-sticky-note-params` (`[search-str]` -> `nil` or `{:sticky-note? true :repo string :page-name string}`)
  - `frontend.sticky-note/sticky-note-allowed-route?` (`[locked-page-name route-or-redirect]` -> `boolean`)
  - `frontend.sticky-note/blocked-shortcut-ids` (`set` of keyword shortcut IDs)
  - `frontend.sticky-note/shortcut-allowed?` (`[sticky-note? shortcut-id]` -> `boolean`)
  - `frontend.sticky-note/open-sticky-note!` (`[repo page-name]`)
  - `frontend.sticky-note/open-in-app!` (`[]`)
  - `frontend.sticky-note/toggle-always-on-top!` (`[]`)
  - `frontend.sticky-note/close-sticky-note!` (`[flush-edit-fn]`)
  - `frontend.sticky-note/notify-page-renamed!` (`[repo old-page-name new-page-name]`)
  - `frontend.state/sticky-note?` (`[]` -> `boolean`)
  - `frontend.state/get-sticky-note-page` (`[]` -> `string | nil`)
  - `frontend.state/set-sticky-note-page!` (`[page-name]`)
  - `frontend.state/sticky-note-always-on-top?` (`[]` -> `boolean`)
  - `frontend.state/set-sticky-note-always-on-top!` (`[pinned?]`)

- [ ] **Step 1: Create feature branch and commit approved design spec**

```bash
git checkout -b feat/sticky-note-window
git add docs/superpowers/specs/2026-12-29-sticky-note-window-design.md docs/superpowers/plans/2026-12-29-sticky-note-window.md
git commit -m "docs: add sticky note window design spec and implementation plan"
```

- [ ] **Step 2: Write the failing unit tests in `src/test/frontend/sticky_note_test.cljs`**

```clojure
(ns frontend.sticky-note-test
  (:require [cljs.test :refer [deftest is testing]]
            [frontend.state :as state]
            [frontend.sticky-note :as sticky-note]))

(deftest parse-sticky-note-params-test
  (testing "returns nil when sticky-note param is absent or false"
    (is (nil? (sticky-note/parse-sticky-note-params "")))
    (is (nil? (sticky-note/parse-sticky-note-params "?foo=bar")))
    (is (nil? (sticky-note/parse-sticky-note-params "?sticky-note=0&page=Test"))))
  (testing "parses standard and special-character page names and repos"
    (let [repo "logseq_local_/Users/me/My Graph"
          page "Project/A & B? #1 100% 笔记"
          search (str "?sticky-note=1&repo=" (js/encodeURIComponent repo)
                      "&page=" (js/encodeURIComponent page))]
      (is (= {:sticky-note? true :repo repo :page-name page}
             (sticky-note/parse-sticky-note-params search))))))

(deftest sticky-note-allowed-route-test
  (testing "allows only :page matching locked page name case-insensitively"
    (is (true? (sticky-note/sticky-note-allowed-route?
                "My Page" {:to :page :path-params {:name "my page"}})))
    (is (true? (sticky-note/sticky-note-allowed-route?
                "My Page" {:data {:name :page} :path-params {:name "MY PAGE"}})))
    (is (false? (sticky-note/sticky-note-allowed-route?
                 "My Page" {:to :page :path-params {:name "Other Page"}})))
    (is (false? (sticky-note/sticky-note-allowed-route?
                 "My Page" {:to :home})))
    (is (false? (sticky-note/sticky-note-allowed-route?
                 "My Page" {:data {:name :settings}})))))

(deftest shortcut-allowed-test
  (testing "blocks navigation and sidebar shortcuts only in sticky-note mode"
    (is (true? (sticky-note/shortcut-allowed? false :go/search)))
    (is (false? (sticky-note/shortcut-allowed? true :go/search)))
    (is (false? (sticky-note/shortcut-allowed? true :go/journals)))
    (is (false? (sticky-note/shortcut-allowed? true :ui/toggle-left-sidebar)))
    (is (false? (sticky-note/shortcut-allowed? true :ui/toggle-right-sidebar)))
    (is (true? (sticky-note/shortcut-allowed? true :editor/undo)))))

(deftest sticky-note-sidebar-guards-test
  (let [orig @state/state]
    (try
      (swap! state/state assoc :ui/sticky-note? true :ui/sidebar-open? false :ui/left-sidebar-open? false)
      (state/open-right-sidebar!)
      (state/toggle-right-sidebar!)
      (state/set-left-sidebar-open?! true)
      (is (false? (:ui/sidebar-open? @state/state)))
      (is (false? (:ui/left-sidebar-open? @state/state)))
      (finally
        (reset! state/state orig)))))
```

- [ ] **Step 3: Run test to verify it fails**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.sticky-note-test`
Expected: FAIL (namespace `frontend.sticky-note` not found).

- [ ] **Step 4: Implement `src/main/frontend/sticky_note.cljs` and update `src/main/frontend/state.cljs`**

- Create `src/main/frontend/sticky_note.cljs` with a namespace docstring.
  - `parse-sticky-note-params [search-str]`: uses `js/URLSearchParams.` to read `"sticky-note"`, `"repo"`, `"page"`; returns `{:sticky-note? true :repo repo :page-name page}` only when `(= "1" (.get params "sticky-note"))` and `page` is non-blank.
  - `current-window-sticky-note-params []`: reads `(some-> js/window .-location .-search)` safely (nil in Node test env).
  - `sticky-note-allowed-route? [locked-page-name route]`: checks `(= :page (or (:to route) (get-in route [:data :name])))` and `(= (util/page-name-sanity-lc locked-page-name) (util/page-name-sanity-lc (get-in route [:path-params :name])))`.
  - `blocked-shortcut-ids`: set of navigation/sidebar/settings shortcuts from `frontend.modules.shortcut.config` (`:go/search`, `:go/search-in-page` excluded so find-in-page works; block `:go/journals`, `:go/home`, `:go/all-pages`, `:go/graph`, `:go/all-journals`, `:go/favorites`, `:go/forward`, `:go/backward`, `:go/next-journal`, `:go/prev-journal`, `:ui/toggle-left-sidebar`, `:ui/toggle-right-sidebar`, `:ui/toggle-contents`, `:ui/toggle-settings`, `:ui/toggle-theme-mode` optional—keep theme toggle allowed!).
  - `shortcut-allowed? [sticky-note? shortcut-id]`: `(or (not sticky-note?) (not (contains? blocked-shortcut-ids shortcut-id)))`.
  - IPC helpers (`open-sticky-note!`, `open-in-app!`, `toggle-always-on-top!`, `close-sticky-note!`, `notify-page-renamed!`) calling `electron.ipc/ipc`. `close-sticky-note!` accepts an optional `flush-edit-fn` (invoked before `(ipc/ipc "window-close")`).
- Update `src/main/frontend/state.cljs`:
  - Read `(sticky-note/current-window-sticky-note-params)` during initial state creation:
    - If present, use `(:repo params)` as initial `:git/current-repo` (without writing to `storage/set`), set `:ui/sticky-note? true`, `:ui/sticky-note-page (:page-name params)`, `:ui/sticky-note-always-on-top? false`, `:ui/left-sidebar-open? false`.
  - Add `sticky-note?`, `get-sticky-note-page`, `set-sticky-note-page!`, `sticky-note-always-on-top?`, `set-sticky-note-always-on-top!`.
  - Guard `sidebar-add-block!`, `open-right-sidebar!`, `toggle-right-sidebar!`, `set-left-sidebar-open?!` to return `nil` when `(sticky-note?)` is true.
  - Avoid clobbering `localStorage` `:git/current-repo` in `set-current-repo!` when `(sticky-note?)` is true.

- [ ] **Step 5: Run tests and lint**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.sticky-note-test && clojure -M:clj-kondo --lint src/main/frontend/sticky_note.cljs src/main/frontend/state.cljs src/test/frontend/sticky_note_test.cljs`
Expected: All assertions in `frontend.sticky-note-test` PASS, 0 clj-kondo errors.

- [ ] **Step 6: Commit**

```bash
git add src/main/frontend/sticky_note.cljs src/main/frontend/state.cljs src/test/frontend/sticky_note_test.cljs
git commit -m "feat(sticky-note): add sticky note state, URL parser, and guard helpers"
```

---

### Task 2: Navigation Lock, Link Suppression & Page Rename Sync

**Files:**
- Modify: `src/main/frontend/handler/route.cljs`
- Modify: `src/main/frontend/handler/repo.cljs`
- Modify: `src/main/frontend/handler/page.cljs`
- Modify: `src/main/frontend/components/block.cljs`
- Modify: `src/main/frontend/modules/shortcut/core.cljs`
- Test: `src/test/frontend/handler/route_test.cljs`

**Interfaces:**
- Consumes: `frontend.state/sticky-note?`, `frontend.state/get-sticky-note-page`, `frontend.state/set-sticky-note-page!`, `frontend.sticky-note/sticky-note-allowed-route?`, `frontend.sticky-note/shortcut-allowed?`, `frontend.sticky-note/notify-page-renamed!`
- Produces:
  - `frontend.handler.route/redirect-to-sticky-note-page!` (`[]` and `[page-name]` — forces navigation to the locked page with `:push false`)

- [ ] **Step 1: Write failing tests in `src/test/frontend/handler/route_test.cljs`**

Add tests covering:
- `sticky-note-redirect-lock-test`: when `:ui/sticky-note? true` and `:ui/sticky-note-page "My Page"`, `route-handler/redirect!` with `{:to :home}` or `{:to :page :path-params {:name "Other"}}` does NOT call `rfe/push-state` or `rfe/replace-state`; `route-handler/redirect!` with `{:to :page :path-params {:name "my page"}}` DOES call it.
- `sticky-note-set-route-match-guard-test`: when `set-route-match!` receives `{:data {:name :home}}` in sticky-note mode, it redirects to the locked page instead of setting `:route-match` to `:home`.

- [ ] **Step 2: Run test to verify it fails**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.handler.route-test`
Expected: FAIL on the new sticky-note route lock tests.

- [ ] **Step 3: Implement route lock, link suppression, shortcut guard, graph-ready redirect, and rename sync**

- In `src/main/frontend/handler/route.cljs`:
  - In `redirect!`: when `(state/sticky-note?)` and `(not (sticky-note/sticky-note-allowed-route? (state/get-sticky-note-page) m))`, return `nil` without calling `rfe/push-state` / `rfe/replace-state`.
  - Add `redirect-to-sticky-note-page!`: navigates with `rfe/replace-state` to `{:to :page :path-params {:name (or page-name (state/get-sticky-note-page))}}`.
  - In `set-route-match!`: if `(and (state/sticky-note?) (not (sticky-note/sticky-note-allowed-route? (state/get-sticky-note-page) route)))`, call `(redirect-to-sticky-note-page!)` and return `nil`.
- In `src/main/frontend/handler/repo.cljs`:
  - In `graph-ready!`: after sending `"graphReady"`, if `(state/sticky-note?)`, call `(route-handler/redirect-to-sticky-note-page!)`.
- In `src/main/frontend/handler/page.cljs`:
  - In `rename!`: when `(state/sticky-note?)` and `(= old-page-name (util/page-name-sanity-lc (state/get-sticky-note-page)))`, update `(state/set-sticky-note-page! new-name)` before redirect and call `(sticky-note/notify-page-renamed! repo old-name new-name)`.
- In `src/main/frontend/components/block.cljs`:
  - In `open-page-ref`: return `nil` immediately when `(state/sticky-note?)` (do not navigate, create page, or open sidebar).
  - In `block-reference` `:on-mouse-down`: skip navigation/sidebar open on left-click when `(state/sticky-note?)`.
  - In `bullet-on-click`: return `nil` immediately when `(state/sticky-note?)`.
- In `src/main/frontend/modules/shortcut/core.cljs`:
  - In the `EventType/SHORTCUT_TRIGGERED` listener (`install-shortcut-handler!`), check `(sticky-note/shortcut-allowed? (state/sticky-note?) id)` before invoking `dispatch-fn`.

- [ ] **Step 4: Run tests and lint**

Run: `clojure -M:test compile test && node static/tests.js -r "frontend.handler.route-test|frontend.sticky-note-test" && clojure -M:clj-kondo --lint src/main/frontend/handler/route.cljs src/main/frontend/handler/repo.cljs src/main/frontend/handler/page.cljs src/main/frontend/components/block.cljs src/main/frontend/modules/shortcut/core.cljs`
Expected: PASS, 0 clj-kondo errors.

- [ ] **Step 5: Commit**

```bash
git add src/main/frontend/handler/route.cljs src/main/frontend/handler/repo.cljs src/main/frontend/handler/page.cljs src/main/frontend/components/block.cljs src/main/frontend/modules/shortcut/core.cljs src/test/frontend/handler/route_test.cljs
git commit -m "feat(sticky-note): lock routing, links, shortcuts, and sync page renames"
```

---

### Task 3: Electron Main Process Sticky Note Window & IPC

**Files:**
- Modify: `src/electron/electron/state.cljs`
- Modify: `src/electron/electron/window.cljs`
- Modify: `src/electron/electron/handler.cljs`
- Modify: `src/electron/electron/core.cljs`
- Modify: `src/electron/electron/utils.js` (pure JS helper `buildStickyNoteUrl` & `stickyNoteKey` so it can be directly tested in `test/electron-js/`)
- Create: `test/electron-js/sticky-note.test.mjs`

**Interfaces:**
- Consumes: `electron.window/MAIN_WINDOW_ENTRY`, `electron.window/switch-to-window!`, `electron.window/setup-window-listeners!`, `electron.window/on-close-actions!`, `electron.handler/broadcast-persist-graph!`, `electron.utils/send-to-renderer`, `electron.utils/*win`
- Produces:
  - `electron.utils/buildStickyNoteUrl(baseUrl, repo, pageName)` -> URL string with encoded `sticky-note=1&repo=...&page=...`
  - `electron.utils/stickyNoteKey(graphDir, pageName)` -> normalized deduplication key string
  - `electron.state/register-sticky-note!`, `unregister-sticky-note!`, `get-sticky-note-window`, `sticky-note-window?`, `update-sticky-note-page!`, `get-non-sticky-windows`
  - `electron.window/create-sticky-note-window!` (`[repo page-name]`)
  - IPC `electron.handler/handle` methods:
    - `:openStickyNoteWindow` (`[repo page-name]`)
    - `:stickyNoteSetAlwaysOnTop` (`[always-on-top?]`)
    - `:stickyNoteOpenInApp` (`[repo page-name]`)
    - `:stickyNoteUpdatePageName` (`[repo old-page-name new-page-name]`)

- [ ] **Step 1: Write failing Electron JS unit test in `test/electron-js/sticky-note.test.mjs`**

Test `buildStickyNoteUrl` and `stickyNoteKey` in `src/electron/electron/utils.js`:
- `buildStickyNoteUrl("lsp://logseq.com/electron.html", "logseq_local_/Users/a/My Graph", "A/B & C? #1 笔记")` produces valid URL whose `searchParams` decode back to `sticky-note="1"`, exact `repo`, exact `page`.
- `stickyNoteKey("/Users/a/graph", "My Page")` equals `stickyNoteKey("/Users/a/graph", "  my page  ")`, and differs for different graphs or different pages.

- [ ] **Step 2: Run test to verify it fails**

Run: `node --test test/electron-js/sticky-note.test.mjs`
Expected: FAIL (`buildStickyNoteUrl` is not a function).

- [ ] **Step 3: Implement `buildStickyNoteUrl` & `stickyNoteKey` in `src/electron/electron/utils.js`, and wire Electron main state, window, handler, and core**

- In `src/electron/electron/utils.js`: export `buildStickyNoteUrl(baseUrl, repo, pageName)` (using `new URL(baseUrl)` + `searchParams.set`) and `stickyNoteKey(graphDir, pageName)` (trimmed lowercase page name + graphDir).
- In `src/electron/electron/state.cljs`:
  - Add `:window/sticky-notes {}` (`key -> win`) and `:window/sticky-note-meta {}` (`win -> {:key k :graph-dir dir :repo repo :page-name page-name}`).
  - Add `register-sticky-note!`, `unregister-sticky-note!`, `get-sticky-note-window`, `sticky-note-window?`, `update-sticky-note-page!`, `get-sticky-note-count`, `get-non-sticky-windows`.
  - Call `unregister-sticky-note!` inside `close-window!`.
- In `src/electron/electron/window.cljs`:
  - Add `get-graph-main-windows [graph-path]` filtering out `(state/sticky-note-window? win)` and destroyed windows.
  - Add `create-sticky-note-window! [repo page-name]`:
    - Builds URL via `js-utils/buildStickyNoteUrl MAIN_WINDOW_ENTRY repo page-name`.
    - Creates `BrowserWindow` with `{:width 460 :height 580 :minWidth 320 :minHeight 280 :frame false :autoHideMenuBar true :show false :backgroundColor "#fff" :webPreferences ...}` (same secure `webPreferences` as `create-main-window!`, plus Linux icon).
    - Offsets position slightly (`+28px` x/y per existing sticky note, cycling mod 8) if a focused/active window exists so multiple sticky notes cascade cleanly.
    - Does NOT use `windowStateKeeper`.
- In `src/electron/electron/handler.cljs`:
  - `:openStickyNoteWindow`: given `[repo page-name]`, compute `dir` via `utils/get-graph-dir`, key via `js-utils/stickyNoteKey`. If an existing non-destroyed sticky note exists for that key, call `win/switch-to-window!` and return. Otherwise persist graph if needed (`broadcast-persist-graph!`), create sticky note via `win/create-sticky-note-window!`, register it in `state/register-sticky-note!`, attach `win/on-close-actions!` and `win/setup-window-listeners!`.
  - `:stickyNoteSetAlwaysOnTop`: calls `(.setAlwaysOnTop win (boolean always-on-top?))` and returns `(boolean always-on-top?)`.
  - `:stickyNoteOpenInApp`: finds a non-sticky window on the same graph via `(first (win/get-graph-main-windows dir))`, falling back to live `@utils/*win` if on the same graph; if found, calls `win/switch-to-window!` and sends `"redirectWhenExists"` `{:page-name page-name}`. If no non-sticky window exists on that graph, registers `:window/once-graph-ready` to redirect to `page-name` and opens a new main window via `(open-new-window!)` (setting `utils/*win` if nil). Then closes the sticky note window via `(.close win)`.
  - `:stickyNoteUpdatePageName`: calls `state/update-sticky-note-page!`.
  - `:theme-loaded`: skip `(.manage (windowStateKeeper) win)` when `(state/sticky-note-window? win)`; still call `(.show win)`.
- In `src/electron/electron/core.cljs`:
  - In `handle-main-window-close!`: compute `multiple-windows?` using non-sticky windows (`(> (count (remove state/sticky-note-window? windows)) 1)`) so open sticky notes don't break macOS hide-on-close of the main window.

- [ ] **Step 4: Run Electron JS tests, compile Electron CLJS, and lint**

Run: `node --test test/electron-js/sticky-note.test.mjs && clojure -M:cljs compile electron && clojure -M:clj-kondo --lint src/electron/electron/state.cljs src/electron/electron/window.cljs src/electron/electron/handler.cljs src/electron/electron/core.cljs`
Expected: Electron JS tests PASS, Electron CLJS compiles cleanly, 0 clj-kondo errors.

- [ ] **Step 5: Commit**

```bash
git add src/electron/electron/utils.js src/electron/electron/state.cljs src/electron/electron/window.cljs src/electron/electron/handler.cljs src/electron/electron/core.cljs test/electron-js/sticky-note.test.mjs
git commit -m "feat(sticky-note): add Electron sticky note window lifecycle and IPC handlers"
```

---

### Task 4: Sticky Note UI Chrome, Focused Page View, Menu Entry Points & i18n

**Files:**
- Create: `src/main/frontend/components/sticky_note.cljs`
- Create: `src/main/frontend/components/sticky_note.css`
- Modify: `src/main/frontend/components/container.cljs`
- Modify: `src/main/frontend/components/page.cljs`
- Modify: `src/main/frontend/components/page_menu.cljs`
- Modify: `src/main/frontend/components/header.cljs`
- Modify: `src/resources/dicts/en.edn`
- Modify: `src/resources/dicts/zh-cn.edn`
- Modify: `src/test/frontend/sticky_note_test.cljs` (add menu/header helper tests if any)

**Interfaces:**
- Consumes: `frontend.sticky-note/open-sticky-note!`, `open-in-app!`, `toggle-always-on-top!`, `close-sticky-note!`, `frontend.state/sub`, `frontend.state/sticky-note?`, `frontend.handler.editor/save-current-block!` (or active edit blur/exit), `frontend.date/today`
- Produces:
  - `frontend.components.sticky-note/sticky-note-header` (Rum component)

- [ ] **Step 1: Add i18n keys to `src/resources/dicts/en.edn` and `src/resources/dicts/zh-cn.edn`**

Add keys:
- `en.edn`:
  - `:page/open-as-sticky-note "Open as Sticky Note"`
  - `:sticky-note/open-in-app "Open in App"`
  - `:sticky-note/pin "Always on Top"`
  - `:sticky-note/unpin "Unpin Window"`
  - `:sticky-note/close "Close"`
- `zh-cn.edn`:
  - `:page/open-as-sticky-note "打开浮窗"`
  - `:sticky-note/open-in-app "在应用内打开"`
  - `:sticky-note/pin "窗口置顶"`
  - `:sticky-note/unpin "取消置顶"`
  - `:sticky-note/close "关闭"`

- [ ] **Step 2: Create `src/main/frontend/components/sticky_note.cljs` and `src/main/frontend/components/sticky_note.css`**

- `sticky-note-header` Rum component (`rum/reactive`):
  - Reads `pinned? (state/sub :ui/sticky-note-always-on-top?)` and `page-name (state/sub :ui/sticky-note-page)`.
  - Renders `div.cp__sticky-note-header` (draggable region `-webkit-app-region: drag`) with:
    - Left/center subtle truncated title (`page-name`) for orientation when scrolled.
    - Right `.cp__sticky-note-actions` (`-webkit-app-region: no-drag`) containing the 3 icon buttons:
      1. Open in App (`ui/icon "external-link"`, `:title (t :sticky-note/open-in-app)`, `:on-click #(sticky-note/open-in-app!)`)
      2. Always on Top (`ui/icon (if pinned? "pinned" "pin")`, active class when `pinned?`, `:title (t (if pinned? :sticky-note/unpin :sticky-note/pin))`, `:on-click #(sticky-note/toggle-always-on-top!)`)
      3. Close (`ui/icon "x"`, `:title (t :sticky-note/close)`, `:on-click #(sticky-note/close-sticky-note! editor-handler/exit-editing!)` — verify exact save/exit fn in `frontend.handler.editor` during implementation so active edits flush to disk before closing).
- `sticky_note.css`:
  - `.ls-sticky-note` compact padding and full-height scrolling layout.
  - `.cp__sticky-note-header` with `-webkit-app-region: drag`, subtle bottom border (`var(--ls-border-color)`), and `.cp__sticky-note-actions` with `-webkit-app-region: no-drag`.
  - `.cp__sticky-note-btn.is-pinned` active accent highlight (`var(--ls-link-text-color)`).
  - `.ls-sticky-note .page-ref, .ls-sticky-note .tag, .ls-sticky-note .block-ref, .ls-sticky-note .bullet-link-wrap { cursor: default; }` so internal links visually signal non-navigation.

- [ ] **Step 3: Wire `container.cljs`, `page.cljs`, `page_menu.cljs`, and `header.cljs`**

- In `src/main/frontend/components/container.cljs`:
  - Read `sticky-note? (state/sub :ui/sticky-note?)`.
  - Add `:ls-sticky-note sticky-note?` to `main.theme-inner` classes.
  - Render `(sticky-note-comp/sticky-note-header)` instead of `(header/header ...)` when `sticky-note?`.
  - Skip rendering `left-sidebar` (inside `main`), `window-controls/container`, `right-sidebar/sidebar`, and `help-button` when `sticky-note?`.
  - Keep `find-in-page/search`, `ui/notification`, `ui/modal`, `shui-toaster`, `shui-dialog`, `select/select-modal`, `custom-context-menu`.
- In `src/main/frontend/components/page.cljs`:
  - Read `sticky-note? (state/sub :ui/sticky-note?)`.
  - Hide plugin page header slots (`page-head-actions-slotted`, `pagebar`), `today-queries`, `scheduled/scheduled-and-deadlines`, `tagged-pages`, `reference/references`, `hierarchy/structures`, and `reference/unlinked-references` when `sticky-note?` is true.
- In `src/main/frontend/components/page_menu.cljs`:
  - Add menu item `{:title (t :page/open-as-sticky-note) :options {:on-click #(sticky-note/open-sticky-note! repo page-original-name)}}` when `(and (util/electron?) (not (state/sticky-note?)) (not whiteboard?))`.
- In `src/main/frontend/components/header.cljs`:
  - In `dropdown-menu`, when `(and (util/electron?) (not (state/sticky-note?)) current-repo (= :home (state/sub [:route-match :data :name])))` and `(empty? page-menu)`, prepend `{:title (t :page/open-as-sticky-note) :options {:on-click #(sticky-note/open-sticky-note! current-repo (date/today))}}` + `{:hr true}`.

- [ ] **Step 4: Run full verification suite**

Run:
1. `pnpm test` (compiles and runs all CLJS unit tests + `pnpm test:electron-js`)
2. `bb dev:lint` (clj-kondo, carve, large-vars, ns-docstrings, validate-translations)
3. `pnpm style:lint` (CSS linting for `sticky_note.css`)
4. `clojure -M:cljs compile app electron` (verifies both frontend and Electron bundles compile cleanly)

Expected: All tests pass, all linters pass with 0 errors, both `:app` and `:electron` compile cleanly.

- [ ] **Step 5: Commit**

```bash
git add src/main/frontend/components/sticky_note.cljs src/main/frontend/components/sticky_note.css src/main/frontend/components/container.cljs src/main/frontend/components/page.cljs src/main/frontend/components/page_menu.cljs src/main/frontend/components/header.cljs src/resources/dicts/en.edn src/resources/dicts/zh-cn.edn
git commit -m "feat(sticky-note): add sticky note header UI, focused page view, menu entry points, and i18n"
```
