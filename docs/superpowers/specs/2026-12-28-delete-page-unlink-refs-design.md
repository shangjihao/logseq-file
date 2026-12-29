# Delete Page: Clean Up Backlink References Design

## Intent & Why
When a user deletes a page inside Logseq via **Delete Page**, `page-handler/delete!` deletes the page's file, blocks, and DataScript entity, but leaves references (`[[Page]]`, `#[[Page]]`, `#Page`, `tags:: [[Page]]`) intact in other pages' files on disk. On every subsequent reindex, `graph-parser` parses those remaining references and recreates virtual page entities for the deleted notes.

## Goals
- When deleting a page from inside Logseq (single page menu or All Pages batch delete), automatically clean up all references to that page across other pages in DataScript and sync the updated pages to disk.
- Transformation rules (case-insensitive page name matching):
  - `[[Old Note]]` → plain text `Old Note` (preserving the written casing inside brackets; Org file link `[[file:.../old.org][Label]]` → `Label`).
  - `#[[Old Note]]` and `#OldNote` → remove the entire tag and collapse redundant horizontal whitespace.
  - `tags:: [[Old Note]]` (and `tags:: Old Note`, `#[[Old Note]]`, `#OldNote`, Org `:tags:` / `#+tags:`) → remove the matching tag item; if other tags remain, preserve them cleanly; if no tags remain, remove the entire `tags::` line and dissoc `:tags` from `:block/properties`.
- No extra checkbox in the Delete Page confirmation dialog.

## Non-Goals & Safety Boundaries
- External filesystem deletions (`watcher_handler.cljs` `"unlink"` and startup scan) must **not** rewrite other files (`:remove-refs?` defaults to `false`), avoiding unintended mass edits from `git checkout`, sync conflicts, or accidental file removals.
- Do not hide or alter legitimate fileless tag/stub pages during reindex.

## Approaches Considered
1. **Clean up backlink references on in-app Delete Page (Selected)**: Reuse the `:block/_refs` → content/properties update → `outliner-file/sync-to-file` pattern from `rename-update-refs!`. Fixes the root cause on disk, prevents resurrection on reindex, and keeps fileless tag pages working.
2. **UI filter for fileless pages + manual cleanup tool**: Safe on disk, but cannot distinguish deleted-note dead links from intentional fileless tag pages.
3. **Tombstone/ignore list in `logseq/`**: Leaves dead `[[Page]]` links in Markdown files and creates conflicts if a page with the same name is recreated later.

## Constraints
- Follow repo conventions in `AGENTS.md`: consistent namespace aliases (`.clj-kondo/config.edn`), vars under 100 lines (`bb lint:large-vars`), no unused vars (`bb lint:carve`), unit tests in `src/test/frontend/handler/page_test.cljs`.
- Ref cleanup in `page-handler/delete!` must run **before** retracting the page entity so `:block/_refs` is still queryable.
