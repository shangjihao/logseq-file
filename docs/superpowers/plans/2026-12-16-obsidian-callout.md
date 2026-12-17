# Obsidian Callout Native Rendering Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Render Obsidian Callout syntax (`> [!type][+/-] Custom Title`) natively in Logseq's frontend using the `.admonitionblock` layout, supporting custom inline-formatted titles, interactive folding, Logseq's 6 existing types, and all 10 additional Obsidian official callout types.

**Architecture:** A pure ClojureScript parser (`frontend.format.callout`) inspects `mldoc`'s `["Quote" l]` block AST and extracts callout metadata, title inlines, and remaining body blocks. `frontend.components.svg` adds the 10 Obsidian icons alongside the existing 6; `frontend.ui` adds a `callout-admonition` Rum component with local fold state and event-stopping title clicks; `frontend.components.block` dispatches `["Quote" l]` through the parser before falling back to `:blockquote`.

**Tech Stack:** ClojureScript, Rum (React), shadow-cljs, `cljs.test` (node-test runner), Tailwind/PostCSS (`common.css`), `mldoc`.

**Spec:** `docs/superpowers/specs/2026-12-16-obsidian-callout-design.md`

## Global Constraints

- Keep Logseq's 6 existing admonition types (`note`, `tip`, `important`, `caution`, `warning`, `pinned`) icons and classes unchanged; keep 2-arity `ui/admonition` 100% backward compatible.
- Add individual SVG icons and semantic colors for all 10 remaining Obsidian official types (`abstract`, `info`, `todo`, `success`, `question`, `failure`, `danger`, `bug`, `example`, `quote`) and resolve official aliases case-insensitively; unknown types fall back to `"note"`.
- Do not modify `mldoc`, `.md` files on disk, or independent exporters (`src/main/frontend/handler/export/*.cljs`).
- Do not add third-party dependencies.
- Ordinary blockquotes must keep identical rendering with zero regressions.
- Clicking a foldable callout title must toggle local view state without triggering block edit mode; clicking the body must still allow normal editing.

## Review Focus

- `mldoc` tokenizing `[!note]` or `[!tip]-` across multiple inline nodes (e.g. separate `["Plain" ...]` / `["Spaces" ...]` nodes) rather than a single `["Plain" ...]` node -> covered in Task 1 `mldoc/->edn` integration tests.
- False-positive matching when `[!note]` is immediately followed by non-whitespace text (e.g. `> [!note]foo`) or lacks `!` (e.g. `> [note]`) -> must return `nil` and render as normal `blockquote`; covered in Task 1.
- Single-line callout with title and no body (e.g. `> [!note] 仅标题` or `> [!tip]- 仅标题`) -> must render title cleanly with `:body-blocks []` and no empty body container; covered in Task 1 and Task 2.
- Nested callout inside a callout (`> [!note] Outer\n> > [!tip] Inner\n> > Body`) -> outer `:body-blocks` must preserve inner `["Quote" ...]` so `markup-elements-cp` renders both recursively; covered in Task 1.
- Switching a block from `> [!tip]+` to `> [!tip]-` during editing and exiting edit mode -> `callout-admonition` must re-sync its default collapsed state when `:foldable` changes; covered in Task 2.

---

## File Structure

- **Create:** `src/main/frontend/format/callout.cljs` — Pure AST parsing (`parse-callout`) and type/alias normalization (`normalize-callout-type`).
- **Create:** `src/test/frontend/format/callout_test.cljs` — Unit and `mldoc/->edn` integration tests for `frontend.format.callout`.
- **Modify:** `src/main/frontend/components/svg.cljs` — Add 10 Obsidian callout SVG icon components (`abstract`, `info`, `todo`, `success`, `question`, `failure`, `danger`, `bug`, `example`, `quote`).
- **Modify:** `src/main/frontend/ui.cljs` — Extend admonition icon dispatch for all 16 types; add `callout-admonition` stateful Rum component supporting optional title and folding.
- **Modify:** `src/main/frontend/common.css` — Add minimal styles for `.callout-title`, `.callout-title.is-foldable`, and `.callout-body`.
- **Modify:** `src/main/frontend/components/block.cljs` — Wire `["Quote" l]` in `markup-element-cp` to `callout/parse-callout` and `ui/callout-admonition`.

---

### Task 1: Callout AST Parser & Type Normalization

**Files:**
- Create: `src/main/frontend/format/callout.cljs`
- Create: `src/test/frontend/format/callout_test.cljs`

**Interfaces:**
- Consumes: `mldoc` block AST (`["Quote" l]`, where `l` is a vector of block AST nodes such as `["Paragraph" inlines]`, `["Quote" ...]`, etc.).
- Produces:
  - `(frontend.format.callout/normalize-callout-type raw-type)` -> string (one of `"note"`, `"tip"`, `"important"`, `"caution"`, `"warning"`, `"pinned"`, `"abstract"`, `"info"`, `"todo"`, `"success"`, `"question"`, `"failure"`, `"danger"`, `"bug"`, `"example"`, `"quote"`)
  - `(frontend.format.callout/parse-callout quote-blocks)` -> `nil` or map:
    ```clojure
    {:raw-type        string           ;; original type text as written (e.g. "tip", "INFO")
     :admonition-type string           ;; normalized canonical type
     :foldable        (nil | :collapsed | :expanded)
     :title-inlines   (nil | vector)   ;; remaining inline AST nodes on first line, or nil if empty
     :body-blocks     vector}          ;; remaining block AST nodes (may be empty [])
    ```

- [ ] **Step 1: Write the failing tests in `src/test/frontend/format/callout_test.cljs`**

```clojure
(ns frontend.format.callout-test
  (:require [cljs.test :refer [deftest is testing are]]
            [frontend.format.callout :as callout]
            [frontend.format.mldoc :as mldoc]
            [logseq.graph-parser.mldoc :as gp-mldoc]))

(defn- parse-md-quote
  "Parse a markdown string via mldoc and return the inner blocks of the first Quote AST node."
  [md]
  (let [ast (mldoc/->edn md (gp-mldoc/default-config :markdown))
        quote-node (some (fn [[node _pos]]
                           (when (= "Quote" (first node)) node))
                         ast)]
    (second quote-node)))

(deftest test-normalize-callout-type
  (testing "existing Logseq 6 types stay unchanged (case-insensitive)"
    (are [raw expected] (= expected (callout/normalize-callout-type raw))
      "note"      "note"
      "NOTE"      "note"
      "tip"       "tip"
      "hint"      "tip"
      "important" "important"
      "caution"   "caution"
      "warning"   "warning"
      "attention" "warning"
      "pinned"    "pinned"))
  (testing "Obsidian 10 types and official aliases normalize to their own canonical types"
    (are [raw expected] (= expected (callout/normalize-callout-type raw))
      "abstract" "abstract"
      "summary"  "abstract"
      "tldr"     "abstract"
      "info"     "info"
      "todo"     "todo"
      "success"  "success"
      "check"    "success"
      "done"     "success"
      "question" "question"
      "help"     "question"
      "faq"      "question"
      "failure"  "failure"
      "fail"     "failure"
      "missing"  "failure"
      "danger"   "danger"
      "error"    "danger"
      "bug"      "bug"
      "example"  "example"
      "quote"    "quote"
      "cite"     "quote"))
  (testing "unknown types fall back to note"
    (is (= "note" (callout/normalize-callout-type "custom-thing")))
    (is (= "note" (callout/normalize-callout-type "")))))

(deftest test-parse-callout-basic-and-custom-title
  (testing "basic callout with no custom title"
    (let [res (callout/parse-callout (parse-md-quote "> [!note]\n> 正文内容"))]
      (is (= "note" (:raw-type res)))
      (is (= "note" (:admonition-type res)))
      (is (nil? (:foldable res)))
      (is (nil? (:title-inlines res)))
      (is (seq (:body-blocks res)))))

  (testing "custom title with inline markdown"
    (let [res (callout/parse-callout (parse-md-quote "> [!note] 关于 **Agent Loop** 的思考\n> Agent Loop 本质上是一个反馈循环。"))]
      (is (= "note" (:admonition-type res)))
      (is (nil? (:foldable res)))
      (is (seq (:title-inlines res)))
      (is (some #(= "Emphasis" (first %)) (:title-inlines res)))
      (is (seq (:body-blocks res)))))

  (testing "foldable collapsed (-) and expanded (+)"
    (let [collapsed (callout/parse-callout (parse-md-quote "> [!tip]- 点击展开详情\n> 默认折叠内容"))
          expanded  (callout/parse-callout (parse-md-quote "> [!tip]+ 实现原理\n> 默认展开内容"))
          no-title  (callout/parse-callout (parse-md-quote "> [!info]-\n> 仅折叠无标题"))]
      (is (= :collapsed (:foldable collapsed)))
      (is (= "tip" (:admonition-type collapsed)))
      (is (seq (:title-inlines collapsed)))
      (is (= :expanded (:foldable expanded)))
      (is (= :collapsed (:foldable no-title)))
      (is (= "info" (:admonition-type no-title)))
      (is (nil? (:title-inlines no-title))))))

(deftest test-parse-callout-edge-cases
  (testing "single-line callout with title and no body"
    (let [res (callout/parse-callout (parse-md-quote "> [!warning] 仅标题"))]
      (is (= "warning" (:admonition-type res)))
      (is (seq (:title-inlines res)))
      (is (= [] (:body-blocks res)))))

  (testing "multi-paragraph callout preserves all body blocks"
    (let [res (callout/parse-callout (parse-md-quote "> [!abstract] 摘要\n>\n> 第一段\n>\n> 第二段"))]
      (is (= "abstract" (:admonition-type res)))
      (is (>= (count (:body-blocks res)) 2))))

  (testing "nested callout preserves inner Quote block"
    (let [res (callout/parse-callout (parse-md-quote "> [!note] 外层\n> > [!tip] 内层\n> > 内层内容"))
          inner-quote (some #(when (= "Quote" (first %)) %) (:body-blocks res))]
      (is (= "note" (:admonition-type res)))
      (is (some? inner-quote))
      (is (= "tip" (:admonition-type (callout/parse-callout (second inner-quote)))))))

  (testing "non-callout blockquotes return nil"
    (is (nil? (callout/parse-callout (parse-md-quote "> 普通引用文本"))))
    (is (nil? (callout/parse-callout (parse-md-quote "> [note] 缺少感叹号"))))
    (is (nil? (callout/parse-callout (parse-md-quote "> [!note]紧贴文字无空格"))))
    (is (nil? (callout/parse-callout [])))))
```

- [ ] **Step 2: Run test to verify it fails**

Run: `clojure -M:test compile test && node static/tests.js -n frontend.format.callout-test`
Expected: FAIL (compile error: namespace `frontend.format.callout` does not exist).

- [ ] **Step 3: Implement `src/main/frontend/format/callout.cljs`**

Implement `normalize-callout-type` and `parse-callout`:
- `alias->type` map covering all 6 Logseq types + 10 Obsidian types + official aliases (`hint`->`tip`, `attention`->`warning`, `summary`/`tldr`->`abstract`, `check`/`done`->`success`, `help`/`faq`->`question`, `fail`/`missing`->`failure`, `error`->`danger`, `cite`->`quote`).
- `parse-callout`:
  - Checks `(first quote-blocks)` is `["Paragraph" inlines]`.
  - Splits `inlines` at the first `["Break_Line"]` or `["Hard_Break_Line"]` into `first-line-inlines` and `rest-inlines`.
  - Consumes leading plain/spaces text nodes (`["Plain" s]` / `["Spaces" s]`) from `first-line-inlines` to assemble the leading prefix up to the first non-plain node (or handles `\n` inside a `Plain` node if present), matches `^\[!([a-zA-Z0-9_-]+)\]([+-])?(?:([ \t]+)(.*))?$` (checking that if there is no whitespace after `]`/`+`/`-`, there are no remaining inline nodes on the first line — so `> [!note]foo` or `> [!note]**bold**` without space is rejected as non-callout, whereas `> [!note]` and `> [!note] **bold**` match).
  - Reconstructs `title-inlines` from any remaining text after the whitespace plus any remaining non-plain inline nodes on the first line (trimming leading/trailing blank-only nodes; `nil` if empty).
  - Builds `body-blocks`: if `rest-inlines` is non-empty, prepends `["Paragraph" (vec rest-inlines)]` to `(rest quote-blocks)`; otherwise `(vec (rest quote-blocks))` (filtering out leading `["Paragraph_Sep" _]` if present).

- [ ] **Step 4: Run tests to verify they pass**

Run: `clojure -M:test compile test && node static/tests.js -n frontend.format.callout-test`
Expected: PASS (all assertions in `frontend.format.callout-test` pass, 0 failures, 0 errors).

- [ ] **Step 5: Commit Task 1**

```bash
git add src/main/frontend/format/callout.cljs src/test/frontend/format/callout_test.cljs
git commit -m "feat: add Obsidian callout AST parser and type normalization"
```

---

### Task 2: Obsidian SVG Icons, `ui/callout-admonition`, and CSS

**Files:**
- Modify: `src/main/frontend/components/svg.cljs:112-125`
- Modify: `src/main/frontend/ui.cljs:825-841`
- Modify: `src/main/frontend/common.css:299-302`

**Interfaces:**
- Consumes: `svg/*` icons, `ui/rotating-arrow`, `frontend.util/stop`.
- Produces:
  - 10 new SVG icon components in `frontend.components.svg`: `abstract`, `info`, `todo`, `success`, `question`, `failure`, `danger`, `bug`, `example`, `quote`.
  - `(frontend.ui/admonition type content)` — unchanged 2-arity signature, now supports all 16 types.
  - `(frontend.ui/callout-admonition {:keys [admonition-type raw-type foldable title content]})` — Rum component rendering `.admonitionblock` with optional title bar and interactive folding.

- [ ] **Step 1: Add the 10 Obsidian callout SVG icons in `src/main/frontend/components/svg.cljs`**

Directly after `pinned` (line 122), add 10 `rum/defc` icon components following the exact `.h-8.w-8.<type>` convention used by `note`/`tip`/`important`/`caution`/`warning`/`pinned`, using Logseq's Tailwind/Radix CSS variables:
- `abstract`: clipboard/summary icon, `:fill "var(--color-cyan-600)"`
- `info`: info-circle icon, `:fill "var(--color-blue-600)"`
- `todo`: check-circle icon, `:fill "var(--color-blue-600)"`
- `success`: check icon, `:fill "var(--color-green-600)"`
- `question`: question-circle icon, `:fill "var(--color-yellow-600)"`
- `failure`: times/x-circle icon, `:fill "var(--color-red-600)"`
- `danger`: bolt/lightning icon, `:fill "var(--color-red-600)"`
- `bug`: bug icon, `:fill "var(--color-red-600)"`
- `example`: list icon, `:fill "var(--color-purple-600)"`
- `quote`: quote-left icon, `:fill "currentColor"`

- [ ] **Step 2: Extend `admonition` and add `callout-admonition` in `src/main/frontend/ui.cljs`**

- Extract `(defn- admonition-icon [type] ...)` mapping all 16 lowercase type strings (`"note"`, `"tip"`, `"important"`, `"caution"`, `"warning"`, `"pinned"`, `"abstract"`, `"info"`, `"todo"`, `"success"`, `"question"`, `"failure"`, `"danger"`, `"bug"`, `"example"`, `"quote"`) to their `svg/*` component.
- Keep `(rum/defc admonition [type content] ...)` using `admonition-icon` with identical DOM output.
- Add `(rum/defcs callout-admonition < rum/reactive (rum/local false ::collapsed?) ... [state {:keys [admonition-type raw-type foldable title content]}])`:
  - Lifecycle: `:will-mount` initializes `::collapsed?` to `(= foldable :collapsed)` and stores `::prev-foldable` atom; `:will-update` (or check in render/did-update) resets `::collapsed?` to `(= foldable :collapsed)` whenever `foldable` changes.
  - When `(and (nil? title) (nil? foldable))`: delegates directly to `(admonition admonition-type content)`.
  - Otherwise: renders:
    - Outer `[:div.flex.flex-row.admonitionblock.align-items.callout-admonition {:class (str type (when collapsed? " is-collapsed"))} ...]`
    - Icon column: `[:div.pr-4.admonition-icon.flex.flex-col.justify-center {:title (string/capitalize (or raw-type type))} (icon)]`
    - Right column `[:div.ml-4.text-lg.flex-1.min-w-0 ...]`:
      - Title bar `[:div.callout-title {:class (when foldable "is-foldable cursor-pointer") :on-mouse-down (when foldable toggle-fn) :on-click (when foldable util/stop)} ...]` containing `(when foldable (rotating-arrow @collapsed?))` and `[:span.callout-title-inner (or title (string/capitalize (or raw-type type)))]`.
      - Body (only when `(some? content)`): `[:div.callout-body {:class (when @collapsed? "hidden")} content]`.

- [ ] **Step 3: Add minimal CSS in `src/main/frontend/common.css`**

Right after `.admonitionblock` (around line 301), add minimal rules for `.callout-title`, `.callout-title.is-foldable`, `.callout-title .rotating-arrow`, and `.callout-body` (clean flex alignment, font-weight for title, subtle spacing between title and body, `user-select: none` on foldable title).

- [ ] **Step 4: Run CSS lint and CLJS test compilation**

Run: `yarn style:lint && clojure -M:test compile test`
Expected: Both exit 0 with no stylelint or CLJS compile errors.

- [ ] **Step 5: Commit Task 2**

```bash
git add src/main/frontend/components/svg.cljs src/main/frontend/ui.cljs src/main/frontend/common.css
git commit -m "feat: add Obsidian callout icons and foldable callout-admonition component"
```

---

### Task 3: Wire Callout Rendering into `block.cljs` & Full Verification

**Files:**
- Modify: `src/main/frontend/components/block.cljs` (require `frontend.format.callout` + update `["Quote" l]` branch around line 3254)

**Interfaces:**
- Consumes: `frontend.format.callout/parse-callout`, `frontend.ui/callout-admonition`, `map-inline`, `markup-elements-cp`.
- Produces: Native callout rendering for all Markdown blocks whose AST contains `["Quote" l]`.

- [ ] **Step 1: Wire `callout/parse-callout` into `["Quote" l]` in `src/main/frontend/components/block.cljs`**

- Add `[frontend.format.callout :as callout]` to `ns` `:require` in `src/main/frontend/components/block.cljs`.
- In `markup-element-cp`, update `["Quote" l]` (line 3254):
  ```clojure
  ["Quote" l]
  (if-let [{:keys [admonition-type raw-type foldable title-inlines body-blocks]}
           (callout/parse-callout l)]
    (ui/callout-admonition
     {:admonition-type admonition-type
      :raw-type        raw-type
      :foldable        foldable
      :title           (when (seq title-inlines)
                         (map-inline config title-inlines))
      :content         (when (seq body-blocks)
                         (markup-elements-cp config body-blocks))})
    (->elem
     :blockquote
     (markup-elements-cp config l)))
  ```

- [ ] **Step 2: Run full test & lint verification**

Run:
1. `clojure -M:test compile test && node static/tests.js -n frontend.format.callout-test`
2. `yarn style:lint`
3. `yarn cljs:lint` (if clj-kondo is available in environment)
Expected: All unit tests pass, stylelint passes, no lint/compile errors introduced in modified files.

- [ ] **Step 3: Commit Task 3**

```bash
git add src/main/frontend/components/block.cljs
git commit -m "feat: render Obsidian callouts in block quote AST"
```
