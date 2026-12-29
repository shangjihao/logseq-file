# Delete Page Backlink Cleanup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Automatically unlink `[[Page]]` to plain text and remove `#[[Page]]`, `#Page`, and `tags::` entries across referencing pages (in DataScript and on disk) when deleting a page inside Logseq.

**Architecture:** Add pure content/property cleanup functions and a DataScript/file-sync helper `remove-page-refs!` in `frontend.handler.page`, gated behind a `:remove-refs?` option (default `false`) on `page-handler/delete!`. Pass `:remove-refs? true` from the in-app Delete Page UI dialogs (`page_menu.cljs` and `components/page.cljs`) without adding a checkbox, leaving external watcher `unlink` non-destructive.

**Tech Stack:** ClojureScript (`shadow-cljs`), DataScript, Rum, `cljs.test`, `clj-kondo`, Babashka (`bb`).

**Spec:** `docs/superpowers/specs/2026-12-28-delete-page-unlink-refs-design.md`

## Global Constraints
- Consistent namespace aliases per `.clj-kondo/config.edn`; vars under 100 lines (`bb lint:large-vars`); no dead code (`bb lint:carve`).
- Case-insensitive page name matching for all reference forms.
- `#[[Page]]` and `#Page` must be processed before `[[Page]]` so `#[[Page]]` does not degrade into `#Page`.
- External file deletions (`watcher_handler.cljs`) must keep `:remove-refs? false`.
- No checkbox added to Delete Page dialogs.
- `remove-page-refs!` must execute before retracting the page entity in `page-handler/delete!`.

## Review Focus
- Page names containing regex metacharacters (e.g. `C++`, `a.b`, `foo (bar)`): must be escaped with `util/escape-regex-chars` so they never break regex compilation or over-match.
- Case-insensitive matching while preserving original casing in plain text: `[[My Note]]` deleted via `"my note"` becomes `My Note`, not `my note`.
- Whitespace & multiline preservation when removing `#[[Page]]` / `#Page`: removing a tag at start, middle, or end of a line must not leave double spaces or strip newlines.
- `tags::` property edge cases: single tag (removes entire `tags::` line cleanly without dangling blank line), middle/first/last tag in comma-separated list, bare unbracketed tag (`tags:: Old Note, Other`), and Org `:tags:` / `#+tags:`.
- Self-referencing blocks on the deleted page itself and `:block/refs` cleanup: self-blocks are ignored (they are retracted anyway), and other referencing blocks have the deleted page's `:db/id` removed from `:block/refs`.

---

### Task 1: Pure Content & Property Reference Cleanup Functions

**Files:**
- Modify: `src/main/frontend/handler/page.cljs` (near `replace-page-ref!` / `replace-tag-ref!`, lines 229–312)
- Test: `src/test/frontend/handler/page_test.cljs`

**Interfaces:**
- Consumes: `frontend.util/escape-regex-chars`, `frontend.util.property/remove-empty-properties`, `logseq.graph-parser.util/page-name-sanity-lc`
- Produces:
  - `(frontend.handler.page/remove-tags-property-ref content page-name format)` -> `string`
  - `(frontend.handler.page/remove-tag-ref content page-name)` -> `string`
  - `(frontend.handler.page/unlink-page-ref content page-name)` -> `string`
  - `(frontend.handler.page/remove-page-refs-from-content content page-name format)` -> `string`
  - `(frontend.handler.page/remove-page-ref-from-properties properties page-name format)` -> `map`

- [ ] **Step 1: Write failing unit tests in `src/test/frontend/handler/page_test.cljs`**

Add `deftest`s covering:
1. `test-unlink-page-ref`:
   - `[[foo]]` → `foo`, `[[Foo Bar]]` with `"foo bar"` → `Foo Bar`
   - `[[C++]]` and `[[foo (bar)]]` (regex metacharacters) → `C++`, `foo (bar)`
   - `[[logseq/foo]]` → `logseq/foo`
   - Org file links `[[file:./foo.org][foo]]` → `foo`, `[[file:./pages/logseq.foo.org][custom label]]` → `custom label`
   - Does not touch unrelated links `[[foobar]]`
2. `test-remove-tag-ref`:
   - `#[[foo bar]]` alone → `""`, `"hello #[[foo bar]] world"` → `"hello world"`, `"hello #[[foo bar]]"` → `"hello"`, `"#[[foo bar]] world"` → `"world"`
   - Case-insensitive `#[[Foo Bar]]` with `"foo bar"` → `""`
   - `#[[C++]]` → `""`
   - `#foo` alone → `""`, `"hello #foo world"` → `"hello world"`, `"#foo #foobar bar#foo"` → `"#foobar bar#foo"`
   - Multiline content preserves `\n`: `"line1 #[[foo]]\nline2"` → `"line1\nline2"`
   - Chinese tags: `"两份健康 #中文 看来"` → `"两份健康 看来"`, `"两份健康 #[[旧笔记]] 看来"` → `"两份健康 看来"`
3. `test-remove-tags-property-ref`:
   - Single tag removes line: `"tags:: [[旧笔记]]"` → `""`, `"title:: A\ntags:: [[旧笔记]]\nauthor:: B"` → `"title:: A\nauthor:: B"`
   - Multiple tags: `"tags:: [[A]], [[旧笔记]], [[B]]"` → `"tags:: [[A]], [[B]]"`, `"tags:: [[旧笔记]], [[B]]"` → `"tags:: [[B]]"`, `"tags:: [[A]], [[旧笔记]]"` → `"tags:: [[A]]"`
   - Bare & hashtag items in `tags::`: `"tags:: 旧笔记, 其他"` → `"tags:: 其他"`, `"tags:: #[[旧笔记]], #其他"` → `"tags:: #其他"`
   - Case-insensitive: `"tags:: [[My Tag]], [[Other]]"` with `"my tag"` → `"tags:: [[Other]]"`
   - Org `:tags:` inside `:PROPERTIES:` drawer (removes `:tags:` line; if drawer becomes empty, removes empty drawer) and `#+tags: [[旧笔记]]`
4. `test-remove-page-refs-from-content`:
   - Combined content with `tags::`, `#[[旧笔记]]`, `#旧笔记`, and `[[旧笔记]]` processed in order so `#[[旧笔记]]` is removed rather than turned into `#旧笔记`
   - Custom property `related:: [[旧笔记]]` → `related:: 旧笔记`
5. `test-remove-page-ref-from-properties`:
   - `{:tags #{"旧笔记" "其他"}}` → `{:tags #{"其他"}}`
   - `{:tags #{"旧笔记"}}` → `{}` (dissocs `:tags`)
   - `{:tags ["旧笔记"]}` → `{}`
   - `{:related "see [[旧笔记]] #[[旧笔记]]"}` → `{:related "see 旧笔记"}`

- [ ] **Step 2: Run unit tests to verify they fail**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.handler.page-test`
Expected: FAIL (new functions not defined).

- [ ] **Step 3: Implement the pure cleanup functions in `src/main/frontend/handler/page.cljs`**

Implement private helper(s) and the 5 functions:
- `remove-tags-property-ref [content page-name format]`: line-by-line scan for Markdown `tags:: ...`, Org `:tags: ...`, or `#+tags: ...`. Split values on `,`, strip surrounding `#`, `[[`, `]]`, and whitespace to compare with `(util/page-name-sanity-lc page-name)`. Drop matching items; if empty, omit the line (and call `property/remove-empty-properties` for `:org`); otherwise rebuild `prefix + (string/join ", " remaining)`.
- `remove-tag-ref [content page-name]`: process line-by-line so `\n` is preserved. First remove case-insensitive `#[[<escaped>]]`, then remove case-insensitive `#<escaped>` with the same boundary rules as `replace-tag-ref!`, collapsing multiple horizontal spaces (`[ \t]{2,}` → `" "`) and trimming horizontal whitespace introduced at line start/end.
- `unlink-page-ref [content page-name]`: replace Org file links `[[file:.*<dot-name>.org][<label>]]` (case-insensitive) with `<label>`, then replace `[[(<escaped>)]]` (case-insensitive) with the captured inner text `$1` (preserving original casing).
- `remove-page-refs-from-content [content page-name format]`: thread `content` through `remove-tags-property-ref` → `remove-tag-ref` → `unlink-page-ref`.
- `remove-page-ref-from-properties [properties page-name format]`: update `:tags` (handling set/vector/string, case-insensitive removal, dissoc when empty) and clean string/collection values in other property keys with `remove-page-refs-from-content`.

- [ ] **Step 4: Run unit tests and clj-kondo to verify they pass**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.handler.page-test && clojure -M:clj-kondo --lint src/main/frontend/handler/page.cljs src/test/frontend/handler/page_test.cljs`
Expected: PASS, 0 lint errors/warnings.

- [ ] **Step 5: Commit**

```bash
git add src/main/frontend/handler/page.cljs src/test/frontend/handler/page_test.cljs
git commit -m "feat(page): add pure helpers to unlink and remove deleted page refs"
```

---

### Task 2: `remove-page-refs!` DB/File Sync & Integration into `page-handler/delete!`

**Files:**
- Modify: `src/main/frontend/handler/page.cljs:352-384`
- Test: `src/test/frontend/handler/page_test.cljs`

**Interfaces:**
- Consumes: Task 1's `remove-page-refs-from-content`, `remove-page-ref-from-properties`, plus `outliner-file/sync-to-file`, `db/entity`, `db/transact!`
- Produces:
  - `(frontend.handler.page/delete! page-name ok-handler & {:keys [delete-file? remove-refs?] :or {delete-file? true remove-refs? false}})`

- [ ] **Step 1: Write failing integration tests in `src/test/frontend/handler/page_test.cljs`**

Using `frontend.test.helper` (`test-db` / `with-reset` or `with-redefs` on `outliner-file/sync-to-file`, `fs/unlink!`, `route-handler/redirect-to-home!`, `ui-handler/re-render-root!`):
1. `test-delete-removes-backlink-refs`:
   - Seed a DataScript DB with target page `old note` (with a self-referencing block) and another page `other` containing blocks with:
     - `see [[Old Note]] here`
     - `note #[[Old Note]] #old`
     - `tags:: [[Old Note]], [[Keep]]` (with `:block/properties {:tags #{"Old Note" "Keep"}}`)
   - Call `(page-handler/delete! "Old Note" #() :delete-file? false :remove-refs? true)`.
   - Assert:
     - Target page `old note` is retracted.
     - Referencing blocks on `other` have updated `:block/content` (`"see Old Note here"`, etc.), updated `:block/properties` (`{:tags #{"Keep"}}`), and no longer contain the deleted page's `:db/id` in `:block/refs`.
     - `outliner-file/sync-to-file` was called for `other`'s page ID (and NOT for the deleted page's ID).
2. `test-delete-keeps-refs-when-remove-refs-false`:
   - Same setup, call `(page-handler/delete! "Old Note" #() :delete-file? false)` (default `:remove-refs? false`).
   - Assert referencing block's `:block/content` is unchanged and `outliner-file/sync-to-file` is not called.

- [ ] **Step 2: Run tests to verify they fail**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.handler.page-test`
Expected: FAIL.

- [ ] **Step 3: Implement `remove-page-refs!` and wire into `delete!` in `src/main/frontend/handler/page.cljs`**

- Add `(defn- remove-page-refs! [repo page] ...)`:
  - Find all referencing blocks via `(:block/_refs page)` (filtering out blocks whose `(:db/id (:block/page b))` equals `(:db/id page)`).
  - For each referencing block, compute new `:block/content` and `:block/properties` using `remove-page-refs-from-content` and `remove-page-ref-from-properties` (passing `(:block/original-name page)` or `(:block/name page)` and `(:block/format block)`).
  - Build transaction data updating changed blocks (`:block/uuid`, `:block/content`, `:block/properties`, `:block/properties-order`, and `:db/retract` for `:block/refs` or updated `:block/refs` set without `(:db/id page)` — retracting `:block/properties` when it becomes empty).
  - Transact to `repo`, then call `(outliner-file/sync-to-file page-id)` for each distinct affected referencing page `{:db/id ...}`.
- Update `delete!` signature to accept `:remove-refs?` (default `false`). When `remove-refs?` is true and `page` exists, call `(remove-page-refs! repo page)` **before** retracting blocks/file/page.

- [ ] **Step 4: Run tests and clj-kondo to verify they pass**

Run: `clojure -M:test compile test && node static/tests.js -r frontend.handler.page-test && clojure -M:clj-kondo --lint src/main/frontend/handler/page.cljs src/test/frontend/handler/page_test.cljs`
Expected: PASS, 0 lint errors/warnings.

- [ ] **Step 5: Commit**

```bash
git add src/main/frontend/handler/page.cljs src/test/frontend/handler/page_test.cljs
git commit -m "feat(page): clean up backlink refs and sync files on delete!"
```

---

### Task 3: Enable `:remove-refs? true` in Delete Page UI Dialogs & Full Verification

**Files:**
- Modify: `src/main/frontend/components/page_menu.cljs:22-29`
- Modify: `src/main/frontend/components/page.cljs:969-976`

**Interfaces:**
- Consumes: Task 2's `(page-handler/delete! page-name ok-handler :remove-refs? true)`
- Produces: In-app Delete Page (single & batch) automatically cleans up backlink references with no extra checkbox.

- [ ] **Step 1: Update `delete-page!` in `src/main/frontend/components/page_menu.cljs` and `batch-delete-dialog` in `src/main/frontend/components/page.cljs`**

- In `src/main/frontend/components/page_menu.cljs`, pass `:remove-refs? true` to `page-handler/delete!`.
- In `src/main/frontend/components/page.cljs`, pass `:remove-refs? true` to `page-handler/delete!` inside `batch-delete-dialog`.
- Verify `src/main/frontend/fs/watcher_handler.cljs` does NOT pass `:remove-refs? true`.

- [ ] **Step 2: Run full unit test suite and linters**

Run:
```bash
pnpm test
bb dev:lint
```
Expected: All unit tests pass, `bb dev:lint` passes with 0 errors.

- [ ] **Step 3: Commit**

```bash
git add src/main/frontend/components/page_menu.cljs src/main/frontend/components/page.cljs
git commit -m "feat(ui): clean up backlink refs on in-app Delete Page"
```
