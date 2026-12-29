(ns frontend.fs.watcher-handler-test
  (:require [cljs.test :refer [is testing use-fixtures]]
            [frontend.config :as config]
            [frontend.db :as db]
            [frontend.fs :as fs]
            [frontend.fs.watcher-handler :as watcher-handler]
            [frontend.handler.file :as file-handler]
            [frontend.handler.ui :as ui-handler]
            [frontend.state :as state]
            [frontend.test.helper :as test-helper
             :include-macros true
             :refer [deftest-async load-test-files with-reset]]
            [promesa.core :as p]))

(use-fixtures :each
  {:before (fn []
             (state/set-current-repo! test-helper/test-db)
             (test-helper/start-test-db!))
   :after (fn []
            (state/set-current-repo! nil)
            (test-helper/destroy-test-db!))})

(deftest-async handle-changed-ignores-hidden-files
  (let [repo-dir "/tmp/test-graph"
        repo (config/get-local-repo repo-dir)
        altered (atom [])]
    (state/set-current-repo! repo)
    (state/set-config! repo {:hidden ["AGENTS.md" "/archived"]})
    (with-reset reset
      [db/get-file (constantly nil)
       file-handler/alter-file (fn [_repo path content _opts]
                                 (swap! altered conj [path content])
                                 (p/resolved nil))
       db/set-file-timestamps! (constantly nil)]
      (watcher-handler/handle-changed! "add" {:dir repo-dir
                                              :path "AGENTS.md"
                                              :content "# Agent instructions"
                                              :stat {:mtime 1000}})
      (watcher-handler/handle-changed! "change" {:dir repo-dir
                                                 :path "archived/old.md"
                                                 :content "- old note"
                                                 :stat {:mtime 1000}})
      (watcher-handler/handle-changed! "add" {:dir repo-dir
                                              :path "pages/visible.md"
                                              :content "- hello"
                                              :stat {:mtime 1000}})
      (-> (p/delay 50)
          (p/then (fn [_]
                    (testing "only non-hidden file events are processed"
                      (is (= [["pages/visible.md" "- hello"]] @altered)))))
          (p/finally reset)))))

(deftest-async load-graph-files-excludes-and-cleans-up-hidden-files
  (let [repo test-helper/test-db
        repo-dir (config/get-repo-dir repo)
        handled (atom [])]
    (load-test-files [{:file/path "AGENTS.md"
                       :file/content "- old agent doc"}
                      {:file/path "pages/visible.md"
                       :file/content "- visible note"}])
    (is (some? (db/get-file repo "AGENTS.md")))
    (is (some? (db/get-page "agents")))
    (state/set-config! repo {:hidden ["AGENTS.md"]})
    (with-reset reset
      [fs/readdir (fn [_dir & _]
                    (p/resolved [(str repo-dir "/AGENTS.md")
                                 (str repo-dir "/pages/visible.md")]))
       fs/stat (fn [_dir _path] (p/resolved {:mtime 1000}))
       fs/read-file (fn [_dir path]
                      (p/resolved (if (= path "AGENTS.md")
                                    "- old agent doc"
                                    "- visible note")))
       watcher-handler/handle-changed! (fn [type payload]
                                         (swap! handled conj [type (:path payload)])
                                         (p/resolved nil))
       ui-handler/re-render-root! (constantly nil)]
      (-> (watcher-handler/load-graph-files! repo nil)
          (p/then (fn [_]
                    (is (= [["change" "pages/visible.md"]] @handled)
                        "Hidden file should not be passed to handle-changed!")
                    (is (nil? (db/get-file repo "AGENTS.md"))
                        "Previously indexed hidden file should be removed from db")
                    (is (nil? (db/get-page "agents"))
                        "Previously indexed hidden page should be removed from db")))
          (p/finally reset)))))

(deftest-async handle-changed-passes-file-timestamps-to-alter-file
  (let [repo-dir "/tmp/test-graph"
        repo (config/get-local-repo repo-dir)
        alter-calls (atom [])
        ts-calls (atom [])
        created-at 1700000000000
        updated-at 1700000900000]
    (state/set-current-repo! repo)
    (state/set-config! repo {})
    (with-reset reset
      [db/get-file (constantly "- old")
       file-handler/backup-file! (constantly (p/resolved nil))
       file-handler/alter-file (fn [_repo path content opts]
                                 (swap! alter-calls conj {:path path :content content :opts opts})
                                 (p/resolved nil))
       db/set-file-timestamps! (fn [_repo path c m]
                                 (swap! ts-calls conj [path c m]))]
      (watcher-handler/handle-changed! "change" {:dir repo-dir
                                                 :path "pages/hello.md"
                                                 :content "- updated"
                                                 :stat {:birthtimeMs created-at
                                                        :mtimeMs updated-at}})
      (-> (p/delay 50)
          (p/then (fn [_]
                    (is (= 1 (count @alter-calls)))
                    (let [opts (:opts (first @alter-calls))]
                      (is (= created-at (:file/created-at opts)))
                      (is (= updated-at (:file/last-modified-at opts))))
                    (is (= [["pages/hello.md" created-at updated-at]] @ts-calls))))
          (p/finally reset)))))
