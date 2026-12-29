(ns frontend.handler.page-timestamps-test
  (:require [cljs.test :refer [deftest is testing use-fixtures]]
            [frontend.db :as db]
            [frontend.handler.file :as file-handler]
            [frontend.handler.repo :as repo-handler]
            [frontend.state :as state]
            [frontend.test.helper :as test-helper :refer [load-test-files]]))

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
    (load-test-files
     [{:file/path "journals/2026_01_01.md"
       :file/content "- see [[Target]] and [[RefOnly]]"
       :file/created-at journal-created
       :file/last-modified-at journal-updated}
      {:file/path "pages/target.md"
       :file/content "- target body"
       :file/created-at target-created
       :file/last-modified-at target-updated}])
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

(deftest batched-parse-preserves-earlier-file-page-timestamps
  (let [repo test-helper/test-db
        a-created 1690000000000
        a-updated 1690000500000
        b-created 1700000000000
        b-updated 1700000100000
        ;; Simulate batched parsing where pages/a.md is parsed before pages/b.md (which references [[A]])
        ;; with :skip-db-transact? true before a single batch db/transact!.
        tx-a (file-handler/alter-file repo "pages/a.md" "- page a"
                                      {:new-graph? true
                                       :from-disk? true
                                       :skip-db-transact? true
                                       :file/created-at a-created
                                       :file/last-modified-at a-updated})
        tx-b (file-handler/alter-file repo "pages/b.md" "- refers to [[A]]"
                                      {:new-graph? true
                                       :from-disk? true
                                       :skip-db-transact? true
                                       :file/created-at b-created
                                       :file/last-modified-at b-updated})
        tx-b' (repo-handler/strip-seen-page-ref-timestamps #{"a"} tx-b)]
    (db/transact! repo (into (vec tx-a) tx-b') {:new-graph? true :from-disk? true})
    (let [page-a (db/entity repo [:block/name "a"])
          page-b (db/entity repo [:block/name "b"])]
      (is (= a-created (:block/created-at page-a)))
      (is (= a-updated (:block/updated-at page-a)))
      (is (= b-created (:block/created-at page-b)))
      (is (= b-updated (:block/updated-at page-b))))))

(deftest set-file-timestamps-syncs-file-and-page
  (let [repo test-helper/test-db
        created-1 1700000000000
        updated-1 1700000100000
        updated-2 1700000900000]
    (load-test-files
     [{:file/path "pages/note.md"
       :file/content "- initial"
       :file/created-at created-1
       :file/last-modified-at updated-1}])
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
