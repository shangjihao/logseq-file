(ns frontend.handler.page-timestamps-test
  (:require [cljs.test :refer [deftest is testing use-fixtures]]
            [frontend.db :as db]
            [frontend.handler.repo :as repo-handler]
            [frontend.state :as state]
            [frontend.test.helper :as test-helper]))

(use-fixtures :each
  {:before (fn []
             (state/set-current-repo! test-helper/test-db)
             (test-helper/start-test-db!))
   :after (fn []
            (state/set-current-repo! nil)
            (test-helper/destroy-test-db!))})

(deftest parse-files-propagates-filesystem-timestamps
  (let [repo test-helper/test-db
        journal-created 1700000100000
        journal-updated 1700000200000
        target-created 1690000000000
        target-updated 1690000500000]
    ;; Journal is parsed before pages/target.md and references [[Target]] and [[RefOnly]].
    (repo-handler/parse-files-and-load-to-db!
     repo
     [{:file/path "journals/2026_01_01.md"
       :file/content "- see [[Target]] and [[RefOnly]]"
       :file/created-at journal-created
       :file/last-modified-at journal-updated}
      {:file/path "pages/target.md"
       :file/content "- target body"
       :file/created-at target-created
       :file/last-modified-at target-updated}]
     {:new-graph? true})
    (let [target-page (db/entity repo [:block/name "target"])
          ref-only-page (db/entity repo [:block/name "refonly"])
          target-file (db/entity repo [:file/path "pages/target.md"])]
      (testing "file-backed page overrides earlier ref-page index timestamp with file timestamps"
        (is (= target-created (:block/created-at target-page)))
        (is (= target-updated (:block/updated-at target-page)))
        (is (= target-created (:file/created-at target-file)))
        (is (= target-updated (:file/last-modified-at target-file))))
      (testing "ref-only page without a file keeps non-nil index timestamps"
        (is (pos-int? (:block/created-at ref-only-page)))
        (is (pos-int? (:block/updated-at ref-only-page)))
        (is (not= target-created (:block/created-at ref-only-page)))))))

(deftest set-file-timestamps-syncs-file-and-page
  (let [repo test-helper/test-db
        created-1 1700000000000
        updated-1 1700000100000
        updated-2 1700000900000]
    (repo-handler/parse-files-and-load-to-db!
     repo
     [{:file/path "pages/note.md"
       :file/content "- initial"
       :file/created-at created-1
       :file/last-modified-at updated-1}]
     {:new-graph? true})
    (testing "updates file and page timestamps with normalized ms"
      (db/set-file-timestamps! repo "pages/note.md" (js/Date. created-1) (js/Date. updated-2))
      (let [page (db/entity repo [:block/name "note"])
            file (db/entity repo [:file/path "pages/note.md"])]
        (is (= created-1 (:block/created-at page)))
        (is (= updated-2 (:block/updated-at page)))
        (is (= created-1 (:file/created-at file)))
        (is (= updated-2 (:file/last-modified-at file)))))
    (testing "when created-at is nil (e.g. Web/Mobile save), preserves existing page :block/created-at"
      (let [updated-3 1700001200000]
        (db/set-file-timestamps! repo "pages/note.md" nil updated-3)
        (let [page (db/entity repo [:block/name "note"])]
          (is (= created-1 (:block/created-at page)))
          (is (= updated-3 (:block/updated-at page))))))))
