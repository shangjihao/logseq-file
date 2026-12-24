(ns frontend.handler.repo-test
  (:require [cljs.test :refer [deftest use-fixtures testing is]]
            [frontend.handler.file :as file-handler]
            [frontend.handler.repo :as repo-handler]
            [frontend.handler.route :as route-handler]
            [frontend.state :as state]
            [frontend.test.helper :as test-helper :refer [load-test-files]]
            [logseq.graph-parser.cli :as gp-cli]
            [logseq.graph-parser.test.docs-graph-helper :as docs-graph-helper]
            [logseq.graph-parser.util.block-ref :as block-ref]
            [frontend.db.model :as model]
            [frontend.db.conn :as conn]
            [clojure.edn :as edn]
            [promesa.core :as p]
            ["path" :as node-path]
            ["fs" :as fs]))

(use-fixtures :each
  {:before (fn []
             (state/set-current-repo! test-helper/test-db)
             (test-helper/start-test-db!))
   :after (fn []
            (state/set-current-repo! nil)
            (test-helper/destroy-test-db!))})

(deftest ^:integration parse-and-load-files-to-db
  (let [graph-dir "src/test/docs-0.9.2"
        _ (docs-graph-helper/clone-docs-repo-if-not-exists graph-dir "v0.9.2")
        repo-config (edn/read-string (str (fs/readFileSync (node-path/join graph-dir "logseq/config.edn"))))
        files (#'gp-cli/build-graph-files graph-dir repo-config)
        _ (test-helper/with-config repo-config
            (repo-handler/parse-files-and-load-to-db! test-helper/test-db files {:re-render? false :verbose false}))
        db (conn/get-db test-helper/test-db)]

    (docs-graph-helper/docs-graph-assertions db graph-dir (map :file/path files))))

(deftest parse-files-and-load-to-db-with-block-refs-on-reload
  (testing "Refs to blocks on a page are retained if that page is reloaded"
    (let [test-uuid "16c90195-6a03-4b3f-839d-095a496d9acd"
          target-page-content (str "- target block\n  id:: " test-uuid)
          referring-page-content (str "- " (block-ref/->block-ref test-uuid))]
      (load-test-files [{:file/path "pages/target.md"
                         :file/content target-page-content}
                        {:file/path "pages/referrer.md"
                         :file/content referring-page-content}])
      (is (= [(parse-uuid test-uuid)] (model/get-all-referenced-blocks-uuid)))

      (load-test-files [{:file/path "pages/target.md"
                         :file/content target-page-content}])
      (is (= [(parse-uuid test-uuid)] (model/get-all-referenced-blocks-uuid))))))

(deftest parse-files-and-load-to-db-with-page-rename
  (testing
    "Reload a file when the disk contents result in the file having a new page name"
    (let [test-uuid "16c90195-6a03-4b3f-839d-095a496d9efc"
          target-page-content (str "- target block\n  id:: " test-uuid)
          referring-page-content (str "- " (block-ref/->block-ref test-uuid))
          update-referring-page-content (str "title:: updatedPage\n- " (block-ref/->block-ref test-uuid))
          get-page-block-count (fn [page-name]
                                 (let [page-id (:db/id (model/get-page page-name))]
                                   (if (some? page-id)
                                     (model/get-page-blocks-count test-helper/test-db page-id)
                                     0)))]
      (load-test-files [{:file/path "pages/target.md"
                         :file/content target-page-content}
                        {:file/path "pages/referrer.md"
                         :file/content referring-page-content}])
      (is (= [(parse-uuid test-uuid)] (model/get-all-referenced-blocks-uuid)))
      (is (= 1 (get-page-block-count "referrer")))
      (is (= 0 (get-page-block-count "updatedPage")))

      (load-test-files [{:file/path "pages/referrer.md"
                         :file/content update-referring-page-content}])
      (is (= [(parse-uuid test-uuid)] (model/get-all-referenced-blocks-uuid)))
      (is (= 0 (get-page-block-count "referrer")))
      (is (= 2 (get-page-block-count "updatedPage"))))))

(deftest load-repo-to-db-respects-hidden-config
  (let [repo "logseq_local_/tmp/test-hidden-repo"]
    (conn/start! repo)
    (try
      (with-redefs [route-handler/redirect-to-home! (constantly nil)]
        (repo-handler/load-repo-to-db!
         repo
         {:refresh? true
          :file-objs [{:file/path "logseq/config.edn"
                       :file/content "{:hidden [\"AGENTS.md\"]}"}
                      {:file/path "AGENTS.md"
                       :file/content "- agent instructions"}
                      {:file/path "pages/visible.md"
                       :file/content "- visible note"}]})
        (is (nil? (model/get-file repo "AGENTS.md"))
            "Hidden file should not be loaded into db by load-repo-to-db!")
        (is (some? (model/get-file repo "pages/visible.md"))
            "Non-hidden file should be loaded into db"))
      (finally
        (conn/remove-conn! repo)))))

(deftest load-new-repo-to-db-respects-global-hidden-config
  (let [repo "logseq_local_/tmp/test-global-hidden-repo"]
    (conn/start! repo)
    (try
      (state/set-global-config! {:hidden ["AGENTS.md"]} "{:hidden [\"AGENTS.md\"]}")
      (with-redefs [route-handler/redirect-to-home! (constantly nil)
                    repo-handler/create-default-files! (constantly nil)]
        (repo-handler/load-new-repo-to-db!
         repo
         {:file-objs [{:file/path "logseq/config.edn"
                       :file/content "{:meta/version 1}"}
                      {:file/path "AGENTS.md"
                       :file/content "- agent instructions"}
                      {:file/path "pages/visible.md"
                       :file/content "- visible note"}]})
        (is (nil? (model/get-file repo "AGENTS.md"))
            "Global :hidden should filter files when repo config does not override :hidden")
        (is (some? (model/get-file repo "pages/visible.md"))))
      (finally
        (state/set-global-config! {} "{}")
        (conn/remove-conn! repo)))))

(deftest alter-config-edn-removes-newly-hidden-files-from-db
  (cljs.test/async
   done
   (let [repo test-helper/test-db]
     (load-test-files [{:file/path "logseq/config.edn"
                        :file/content "{:hidden []}"}
                       {:file/path "AGENTS.md"
                        :file/content "- agent instructions"}
                       {:file/path "pages/visible.md"
                        :file/content "- visible note"}])
     (is (some? (model/get-file repo "AGENTS.md")))
     (is (some? (model/get-page "agents")))
     (-> (p/do!
          (file-handler/alter-file repo "logseq/config.edn" "{:hidden [\"AGENTS.md\"]}"
                                   {:from-disk? true})
          (p/delay 50))
         (p/then (fn [_]
                   (is (nil? (model/get-file repo "AGENTS.md"))
                       "Hidden file should be retracted from db after config.edn update")
                   (is (nil? (model/get-page "agents"))
                       "Hidden page should be retracted from db after config.edn update")
                   (is (some? (model/get-file repo "pages/visible.md"))
                       "Non-hidden file should remain in db")))
         (p/finally done)))))
