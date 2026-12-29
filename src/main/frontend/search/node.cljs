(ns frontend.search.node
  "NodeJS implementation of search protocol"
  (:require [cljs-bean.core :as bean]
            [electron.ipc :as ipc]
            [frontend.search.db :as search-db]
            [frontend.search.protocol :as protocol]
            [frontend.util.perf :as perf]
            [promesa.core :as p]
            [frontend.state :as state]))

(defrecord Node [repo]
  protocol/Engine
  (query [_this q opts]
    (p/let [result (ipc/ipc "search-blocks" repo q opts)
            result (bean/->clj result)]
      (keep (fn [{:keys [content uuid page]}]
              (when-not (> (count content) (state/block-content-max-length repo))
                {:block/uuid uuid
                 :block/content content
                 :block/page page})) result)))
  (query-page [_this q opts]
    (p/let [result (ipc/ipc "search-pages" repo q opts)
            result (bean/->clj result)]
      (keep (fn [{:keys [content snippet uuid]}]
              (when-not (> (count content) (* 10 (state/block-content-max-length repo)))
                {:block/uuid uuid
                 :block/snippet snippet})) result)))
  (rebuild-blocks-indice! [_this]
    (let [t0 (perf/now-ms)
          blocks-indice (search-db/build-blocks-indice repo)
          t1 (perf/now-ms)
          _ (perf/record-duration! repo :search/build-blocks-js (- t1 t0))
          pages-indice (search-db/build-pages-indice repo)
          t2 (perf/now-ms)
          _ (perf/record-duration! repo :search/build-pages-js (- t2 t1))]
      (-> (ipc/ipc "rebuild-indice" repo blocks-indice pages-indice)
          (p/finally (fn [& _]
                       (perf/record-duration! repo :search/ipc-rebuild (- (perf/now-ms) t2)))))))
  (transact-blocks! [_this data]
    (ipc/ipc "transact-blocks" repo (bean/->js data)))
  (truncate-blocks! [_this]
    (ipc/ipc "truncate-indice" repo))
  (transact-pages! [_this data]
    (ipc/ipc "transact-pages" repo (bean/->js data)))
  (remove-db! [_this]
    (ipc/ipc "remove-db" repo)))
