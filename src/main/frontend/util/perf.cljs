(ns frontend.util.perf
  "Lightweight performance timing instrumentation for graph indexing and loading.")

(defonce ^:private *sessions (atom {}))

(def ^:private max-slow-files 5)

(defn now-ms
  "Returns high-resolution monotonic timestamp in milliseconds."
  []
  (if (and (exists? js/performance) (.-now js/performance))
    (.now js/performance)
    (.now js/Date)))

(defn start-session!
  "Starts a new timing session for `repo` with keyword `label` (e.g. :re-index)."
  [repo label]
  (when repo
    (swap! *sessions assoc repo
           {:label label
            :started-at (now-ms)
            :phases {}
            :meta {}
            :slow-files []})))

(defn active?
  "Returns true if a timing session is currently active for `repo`."
  [repo]
  (boolean (and repo (contains? @*sessions repo))))

(defn record-duration!
  "Accumulates `duration-ms` into `phase-key` for an active `repo` session."
  [repo phase-key duration-ms]
  (when (and repo (contains? @*sessions repo))
    (swap! *sessions update-in [repo :phases phase-key]
           (fn [{:keys [total-ms count] :or {total-ms 0 count 0}}]
             {:total-ms (+ total-ms duration-ms)
              :count (inc count)}))))

(defn record-meta!
  "Records metadata `k` -> `v` on an active `repo` session."
  [repo k v]
  (when (and repo (contains? @*sessions repo))
    (swap! *sessions assoc-in [repo :meta k] v)))

(defn record-slow-file!
  "Tracks the top slowest parsed files for an active `repo` session."
  [repo file-path duration-ms]
  (when (and repo (contains? @*sessions repo))
    (swap! *sessions update-in [repo :slow-files]
           (fn [files]
             (if (and (>= (count files) max-slow-files)
                      (<= duration-ms (:ms (peek files))))
               files
               (->> (conj files {:file file-path :ms duration-ms})
                    (sort-by :ms >)
                    (take max-slow-files)
                    vec))))))

(defn- round2
  [n]
  (/ (js/Math.round (* n 100)) 100))

(defn- format-summary
  [{:keys [label started-at phases meta slow-files]} finished-at]
  (let [wall-ms (max 0.01 (- finished-at started-at))
        rows (->> phases
                  (sort-by (comp :total-ms val) >)
                  (mapv (fn [[k {:keys [total-ms count]}]]
                          {:phase (if (namespace k)
                                    (str (namespace k) "/" (name k))
                                    (name k))
                           :total-ms (round2 total-ms)
                           :pct (round2 (* 100 (/ total-ms wall-ms)))
                           :count count
                           :avg-ms (round2 (/ total-ms (max 1 count)))})))]
    {:label label
     :total-ms (round2 wall-ms)
     :meta meta
     :phases rows
     :slow-files (mapv #(update % :ms round2) slow-files)}))

(defn- log-summary!
  [repo {:keys [label total-ms meta phases slow-files]}]
  (let [header (str "[logseq:perf] " (name label) " (" repo ") — " total-ms " ms")]
    (if (.-group js/console)
      (.group js/console header)
      (.info js/console header))
    (when (seq meta)
      (.info js/console "Meta:" (clj->js meta)))
    (if (and (seq phases) (.-table js/console))
      (.table js/console (clj->js phases))
      (.info js/console "Phases:" (clj->js phases)))
    (when (seq slow-files)
      (.info js/console "Slowest files:" (clj->js slow-files)))
    (when (.-groupEnd js/console)
      (.groupEnd js/console))))

(defn finish-session!
  "Ends the active timing session for `repo`, logs a breakdown report, and returns the summary map."
  ([repo]
   (finish-session! repo {:log? true}))
  ([repo {:keys [log?] :or {log? true}}]
   (when-let [session (get @*sessions repo)]
     (swap! *sessions dissoc repo)
     (let [summary (format-summary session (now-ms))]
       (when log?
         (log-summary! repo summary))
       summary))))
