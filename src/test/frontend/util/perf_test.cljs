(ns frontend.util.perf-test
  (:require [cljs.test :refer [deftest is testing]]
            [frontend.util.perf :as perf]))

(deftest perf-session-lifecycle-test
  (testing "records durations, metadata, and top-5 slowest files"
    (let [repo "logseq_local_/tmp/perf-test"]
      (is (false? (perf/active? repo)))
      ;; No-op when inactive
      (perf/record-duration! repo :fs/get-files 100)
      (is (nil? (perf/finish-session! repo {:log? false})))

      (perf/start-session! repo :re-index)
      (is (true? (perf/active? repo)))

      (perf/record-meta! repo :supported-files 42)
      (perf/record-duration! repo :parse/file 12.5)
      (perf/record-duration! repo :parse/file 7.5)
      (perf/record-duration! repo :db/transact 50)

      (doseq [[f ms] [["a.md" 5] ["b.md" 25] ["c.md" 10]
                      ["d.md" 40] ["e.md" 15] ["f.md" 30] ["g.md" 2]]]
        (perf/record-slow-file! repo f ms))

      (let [summary (perf/finish-session! repo {:log? false})]
        (is (false? (perf/active? repo)))
        (is (= :re-index (:label summary)))
        (is (= {:supported-files 42} (:meta summary)))
        (is (number? (:total-ms summary)))
        ;; Sorted by total-ms descending
        (is (= ["db/transact" "parse/file"] (mapv :phase (:phases summary))))
        (is (= {:total-ms 50 :count 1 :avg-ms 50}
               (select-keys (first (:phases summary)) [:total-ms :count :avg-ms])))
        (is (= {:total-ms 20 :count 2 :avg-ms 10}
               (select-keys (second (:phases summary)) [:total-ms :count :avg-ms])))
        ;; Top 5 slowest files descending
        (is (= ["d.md" "f.md" "b.md" "e.md" "c.md"]
               (mapv :file (:slow-files summary))))))))
