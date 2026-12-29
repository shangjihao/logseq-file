# Sticky Note Window (浮窗编辑) Design

Date: 2026-12-29

## 1. Intent & Why

Users want a Flomo-style floating note window ("Sticky Note / 浮窗编辑") in Logseq desktop so they can jot down notes alongside other applications without switching back and forth to the full Logseq workspace. The floating window must provide the exact same editing experience as the main Logseq editor while staying focused on a single page—free of sidebars, navigation chrome, backlinks, or accidental navigation away from the note.

## 2. Goals, Non-Goals, and Anti-Goals

### Goals
- Open any Logseq page (regular page or journal page) in a standalone desktop floating window from the page's top-right `...` menu (`Open as Sticky Note` / `打开浮窗`).
- Provide a 100% identical editing experience to the main Logseq editor (outlining, `[[page]]` and `/` autocomplete, block properties, undo/redo, copy/paste, drag-and-drop, themes, editing keyboard shortcuts).
- Provide a minimal draggable top bar with exactly three window controls:
  1. **Open in App / 在应用内打开**: Focus the main Logseq window on that graph and navigate it to this page.
  2. **Always on Top / 窗口置顶**: Toggle OS-level always-on-top pinning (`BrowserWindow.setAlwaysOnTop`) with a clear active indicator.
  3. **Close / 关闭**: Close the sticky note window cleanly.
- Lock the floating window to its single page: hide sidebars, regular header, backlinks/references, and disable internal navigation (clicking `[[page]]`, `#tag`, block references, bullet zoom-in, etc. does not navigate).
- Allow multiple sticky note windows for different pages simultaneously; opening a sticky note for a page that already has one focuses the existing window instead of creating a duplicate.
- Keep edits automatically synced between the sticky note window and the main window (and on disk).

### Non-Goals
- Opening a single zoomed block or whiteboard as a sticky note (pages and journals only).
- Web browser or mobile (Capacitor) support—this is an Electron desktop feature.
- Global OS-wide hotkey or tray quick-capture entry point (can be added later).
- Custom window opacity / transparency or per-note color themes.

### Anti-Goals
- **Degraded editing experience**: Any approach that breaks focus, text selection, autocomplete popups, drag-and-drop, or editing shortcuts compared to the main editor is unacceptable.
- **Accidental navigation**: Clicking a `[[page]]` link, `#tag`, block reference, block bullet, or pressing navigation shortcuts (`Cmd/Ctrl+K`, Go Home, etc.) must never navigate the sticky note away to another page or open a sidebar.
- **Corrupting main window state**: Opening, resizing, or closing sticky note windows must never overwrite the main window's saved bounds (`electron-window-state`), break macOS hide-on-close behavior, or lose unsaved edits.

## 3. Constraints

- **Desktop (Electron) only**: Only shown and active when `(util/electron?)` is true.
- **Editor DOM coupling**: Core editor modules (`frontend.handler.editor`, `frontend.components.editor`, `frontend.components.block`) make 50+ direct `js/document` / `gdom/getElement` / `js/window` calls. The sticky note editor must run in its own browser document/window context.
- **Existing multi-window sync**: Logseq OG already supports multiple Electron windows on the same graph via `electron.window`, `electron.state` (`:window/graph`), shared `fs-watcher`, `dbsync`, and `persistGraph` / `broadcastPersistGraphDone`.
- **Codebase conventions**: Follow `AGENTS.md` (consistent aliases per `.clj-kondo/config.edn`, vars under 100 lines, namespace docstrings, `bb dev:lint`, unit tests via `pnpm test`).

## 4. Approaches Considered

### Approach 1 (Selected): Dedicated Electron `BrowserWindow` + Sticky Note Mode
Spawn a lightweight Electron `BrowserWindow` loading `MAIN_WINDOW_ENTRY` with URL query parameters (e.g., `?sticky-note=1&page=<encoded-page-name>&repo=<encoded-repo>`). On boot, the renderer detects sticky-note mode and renders a stripped-down layout (draggable sticky-note header + focused page editor) with route/link navigation locked to the target page.
- **Trade-offs**:
  - *Pros*: 100% identical editor experience with zero DOM/document mismatch bugs; native `setAlwaysOnTop` and OS window management; reuses existing multi-window file watching, `dbsync`, themes, and persistence; naturally supports multiple sticky notes.
  - *Cons*: Each sticky note runs in its own Electron renderer process, incurring a brief graph cache load on open (similar to `New Window`) and additional memory per open sticky note.

### Approach 2 (Rejected): `window.open("about:blank")` + `rum/mount` (like PDF viewer in `frontend.extensions.pdf.windows`)
Open a blank child window sharing the main renderer's JS context and DataScript DB, and mount the page component into its DOM.
- **Why rejected**: Logseq's editor has 50+ direct `js/document` and `js/window` references. Mounting the editor into a different `Document` breaks focus, selection, autocomplete popups, drag-and-drop, and keyboard handlers across the editor.

### Approach 3 (Rejected): In-App Floating Modal (`react-draggable`)
Render a draggable floating card inside the main Logseq window.
- **Why rejected**: Cannot float independently outside the main Logseq window or stay pinned above other desktop applications.

## 5. Design Details

### 5.1 Entry Point
- **Specific Page (`/page/:name`, regular page or journal page)**: In [page_menu.cljs](file:///home/antigravity/shangjihao/logseq-file/src/main/frontend/components/page_menu.cljs), add a menu item when `(util/electron?)` is true, the target is a non-whiteboard, non-block page, and the current window is **not** already a sticky note window:
  - English (`en.edn`): `"Open as Sticky Note"` (key `:page/open-as-sticky-note`)
  - Simplified Chinese (`zh-CN.edn`): `"打开浮窗"`
  - Other locales fall back to English as standard in Logseq i18n.
- **Journals Feed Home (`:home`)**: In [header.cljs](file:///home/antigravity/shangjihao/logseq-file/src/main/frontend/components/header.cljs), when on the `:home` Journals feed (where `page-menu` returns `nil`) and `(util/electron?)` is true and not in sticky-note mode, also include the same `"Open as Sticky Note"` / `"打开浮窗"` item in the top-right `...` menu; clicking it opens **today's journal** (`(date/today)`) as a sticky note.
- Clicking the menu item persists the current graph DB cache first (following the same pattern as `New Window`) and invokes the Electron IPC action `:openStickyNoteWindow` with `{:repo repo :page-name page-original-name}`.

### 5.2 Electron Main Process & Window Management
- **Sticky Note Registry** in [state.cljs](file:///home/antigravity/shangjihao/logseq-file/src/electron/electron/state.cljs):
  - Track open sticky note windows separately from main windows, e.g. `:window/sticky-notes` mapping `[repo-dir normalized-page-name] -> BrowserWindow` (and/or `win -> {:type :sticky-note :repo repo :page-name page-name}`).
  - Duplicate check: When `:openStickyNoteWindow` is called for a `[repo-dir normalized-page-name]` that already has a live (non-destroyed) sticky note window, call `win/switch-to-window!` on the existing window instead of creating a new one.
- **Window Creation** in [window.cljs](file:///home/antigravity/shangjihao/logseq-file/src/electron/electron/window.cljs):
  - Add `create-sticky-note-window!` with compact defaults (e.g. width `460`, height `580`, `minWidth 320`, `minHeight 280`), frameless/hidden titlebar (`frame: false` on Windows/Linux, `titleBarStyle: "hidden"` or frameless on macOS so we render a clean unified 3-button top bar without macOS traffic lights colliding with our custom controls—builder may verify macOS rounded corners/dragging with `frame: false` vs `titleBarStyle: "hidden"` with hidden traffic lights).
  - Do **not** bind `electron-window-state` (`windowStateKeeper`) to sticky note windows—neither on creation nor in `:theme-loaded`—so sticky notes never overwrite the main window's saved size/position.
  - Cascade/offset position slightly when multiple sticky notes are opened so they don't stack directly on top of each other.
  - Build the entry URL by appending query params to `MAIN_WINDOW_ENTRY`: `?sticky-note=1&repo=<encoded>&page=<encoded>`.
  - Attach `win/setup-window-listeners!` and `win/on-close-actions!` so external links open in the OS browser, context menu works, and closing cleans up `:window/graph`, `:window/sticky-notes`, asset roots, and watchers when orphaned.
- **IPC Handlers** in [handler.cljs](file:///home/antigravity/shangjihao/logseq-file/src/electron/electron/handler.cljs):
  - `:openStickyNoteWindow` (`[repo page-name]`): persist graph cache if another window is on the same graph, deduplicate against `:window/sticky-notes`, else create & register sticky note window.
  - `:stickyNoteSetAlwaysOnTop` (`[always-on-top?]`): calls `(.setAlwaysOnTop win (boolean always-on-top?))` on the sender window and returns the new boolean state.
  - `:stickyNoteOpenInApp` (`[repo page-name]`): finds an existing non-sticky window for that graph (or falls back to `@*win` / opens a new main window if none exists), shows & focuses it via `win/switch-to-window!`, sends `"redirectWhenExists"` `{:page-name page-name}` to that main window, and closes the sticky note window. *(Agent call: closing the sticky note after "Open in App" matches Flomo's "hand off back to main app" workflow; user can override to keep it open if preferred.)*
  - `:stickyNoteUpdatePageName` (`[repo old-page-name new-page-name]`): updates the registry key in `:window/sticky-notes` if the user renames the page inside the sticky note.
  - `:theme-loaded`: skip `(.manage (windowStateKeeper) win)` when `win` is a sticky note window; still call `(.show win)`.
- **Main Window Close / Quit Interaction** in [core.cljs](file:///home/antigravity/shangjihao/logseq-file/src/electron/electron/core.cljs):
  - On macOS, `handle-main-window-close!` checks `multiple-windows?` to decide whether to hide vs destroy the main window. Sticky note windows should **not** trick `handle-main-window-close!` into destroying `@*win` if the user closes the main window while a sticky note is open (or if destroyed, `:stickyNoteOpenInApp` must still be able to reopen a main window). Specifically, count non-sticky windows for `multiple-windows?` and handle `@*win` fallback cleanly in `:stickyNoteOpenInApp`.

### 5.3 Frontend Boot & State
- Parse `js/window.location.search` (`URLSearchParams`) on startup (in a small dedicated helper namespace, e.g. `frontend.sticky-note` or in `frontend.state`):
  - Detect `sticky-note=1`, extract `repo` and `page`.
  - Store in `frontend.state` (e.g. `:ui/sticky-note? true`, `:ui/sticky-note-page page-name`, `:ui/sticky-note-always-on-top? false`).
  - Default `always-on-top?` is `false` *(Agent call: starts unpinned until the user clicks Pin, avoiding unexpected obstruction of other apps)*.
- **Target Repo & Page Boot**:
  - When booting in sticky-note mode, ensure the renderer loads the requested `repo` (from URL param, without relying on `localStorage` race conditions if possible, or by passing it into repo initialization) and navigates directly to `{:to :page :path-params {:name page-name}}` once the graph is ready.
  - Ensure left sidebar and right sidebar stay closed (`:ui/left-sidebar-open? false`, `:ui/sidebar-open? false`) without persisting those closed states back to `localStorage` so the main window's sidebar preferences aren't clobbered.

- **Plugin Runtime (`LSPluginCore`)**: Sticky note windows boot the standard Logseq plugin runtime (same as `New Window`) so plugin themes, slash commands, and editor extensions work identically. Navigation/sidebar guards in §5.5 prevent plugin SDK calls (e.g. `pushState`, `openInRightSidebar`) from navigating the sticky note away or opening sidebars.

### 5.4 Sticky Note UI Layout & Controls
- In [container.cljs](file:///home/antigravity/shangjihao/logseq-file/src/main/frontend/components/container.cljs):
  - Add CSS class `:ls-sticky-note` on `main.theme-inner` when in sticky-note mode.
  - Replace `(header/header ...)` with a dedicated `(sticky-note-header)` component:
    - Full-width compact draggable titlebar (`-webkit-app-region: drag`) with non-draggable (`-webkit-app-region: no-drag`) action buttons on the right.
    - Displays subtle page title (or minimal drag handle when scrolled) on the left/center, and the **3 action buttons** on the right with clear tooltips (localized `en` + `zh-CN`):
      1. **Open in App / 在应用内打开** — calls `:stickyNoteOpenInApp`.
      2. **Always on Top / 窗口置顶** (or **取消置顶** when active) — toggles `:stickyNoteSetAlwaysOnTop` and shows active visual highlight when pinned.
      3. **Close / 关闭** — flushes any pending edit/save and calls `:window-close`.
  - Do **not** render:
    - Left sidebar (`left-sidebar`)
    - Right sidebar (`right-sidebar/sidebar`)
    - Standard `window-controls/container` (the sticky note header provides Close, and sticky notes are compact floating cards without max/min chrome)
    - `help-button`
    - Keep `find-in-page/search` working (`Cmd/Ctrl+F` within the note).
- In [page.cljs](file:///home/antigravity/shangjihao/logseq-file/src/main/frontend/components/page.cljs):
  - When `:ui/sticky-note?` is true:
    - Render the page title (editable as normal; if renamed, sync the locked page name to state and Electron main process) and the `page-blocks-cp` editor.
    - Hide:
      - `today-queries`
      - `scheduled/scheduled-and-deadlines`
      - `tagged-pages`
      - `reference/references` (Linked References)
      - `hierarchy/structures`
      - `reference/unlinked-references` (Unlinked References)
      - Plugin page header UI slots (`page-head-actions-slotted`, `pagebar`) to keep the sticky note uncluttered.

### 5.5 Navigation Lock & Link Behavior (Option 1A)
In sticky-note mode, the window must stay locked to its page:
1. **Route-level guard** in [route.cljs](file:///home/antigravity/shangjihao/logseq-file/src/main/frontend/handler/route.cljs):
   - In `redirect!` (and `set-route-match!`), when sticky-note mode is active, only allow routing to `:page` matching the currently locked page name (case-insensitive normalized). Ignore all other redirects (`:home`, `:all-pages`, `:graph`, `:settings`, other `:page` names, `:file`, etc.).
2. **Page references & tags** (`[[page]]`, `#tag`) in [block.cljs](file:///home/antigravity/shangjihao/logseq-file/src/main/frontend/components/block.cljs):
   - In `open-page-ref`, if `(state/sticky-note?)`, return immediately without navigating, creating a page, or opening in right sidebar (including `Shift+Click`).
   - Still allow clicking into the block to edit the markdown text as normal! Important: clicking a `[[page]]` link inside a block in Logseq normally calls `(util/stop e)` in `open-page-ref` to prevent entering edit mode. In sticky-note mode, either let the click enter block edit mode naturally (don't call `util/stop` and don't navigate) OR make it a clean no-op with `cursor: default`—actually, letting the click either do nothing or enter edit mode on the block without navigating is great; let's specify: **do not navigate, do not open right sidebar, do not create page; style `.ls-sticky-note .page-ref, .ls-sticky-note .tag` with `cursor: default` (or `text`) so it doesn't look clickable for navigation**.
3. **Block references `((uuid))` & block bullet zoom-in**:
   - Guard block-bullet click (zoom into block) and block-reference click handlers so they do not navigate to a block page or open the right sidebar in sticky-note mode.
4. **Sidebar & Global Navigation Shortcuts**:
   - Block `state/sidebar-add-block!` (no-op in sticky-note mode so Shift+Click or shortcuts never open the right sidebar).
   - Suppress global navigation shortcuts in sticky-note mode (`go/search` / `Cmd+K`, `go/home`, `go/journals`, `go/all-pages`, `go/graph`, `go/settings`, `ui/toggle-left-sidebar`, `ui/toggle-right-sidebar`, `go/forward`, `go/backward`).
   - Keep all **editor** shortcuts working (undo/redo, indent/outdent, bold/italic, copy/paste, slash commands, `[[` autocomplete, block move up/down, collapse/expand block, find-in-page).
5. **External Links**:
   - External `http://`, `https://`, `mailto:` links continue to open in the user's default system browser via Electron's existing `open-default-app!`.

### 5.6 Edge Cases
- **Closing while editing**: Before closing the sticky note via the Close button (or OS close), trigger save/blur on any active editing block so the latest keystrokes are written to disk and synced before `close-handler` runs.
- **Renaming the page inside the sticky note**: When `page-title` rename succeeds in sticky-note mode, update `:ui/sticky-note-page` in state, update the route to the new page name (bypassing the lock for the rename itself), and notify Electron via `:stickyNoteUpdatePageName`.
- **Page deleted in main window**: If the locked page is deleted externally while the sticky note is open, show a clean empty/missing state without crashing; the user can close the sticky note.

## 6. What's Left to the Builder

- Exact Tabler icon selection and visual styling (padding, hover states, pin active color) using Logseq's existing CSS custom properties (`var(--ls-primary-background-color)`, `var(--ls-border-color)`, etc.).
- Exact macOS vs Windows/Linux frameless window flags (e.g., `frame: false` vs `titleBarStyle: "hidden"` with traffic lights disabled) to ensure clean dragging and rounded corners on all platforms.
- Exact layout/spacing of the sticky note container padding so the page title and blocks fit comfortably in a ~460px-wide window.
- Unit test and Electron JS / CLJS test structure covering sticky-note URL parsing, route locking, `open-page-ref` / `sidebar-add-block!` suppression, and Electron sticky-note window registry deduplication.
