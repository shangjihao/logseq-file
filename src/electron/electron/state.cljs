(ns electron.state
  (:require ["/electron/utils" :as js-utils]
            ["path" :as node-path]
            [clojure.core.async :as async]
            [clojure.string :as string]
            [electron.configs :as config]
            [medley.core :as medley]))

(defonce persistent-dbs-chan (async/chan 1))

(defonce state
  (atom {:config (config/get-config)

         ;; window -> current graph
         :window/graph {}

         ;; sticky-note key -> BrowserWindow
         :window/sticky-notes {}

         ;; BrowserWindow -> {:key string :graph-dir string :repo string :page-name string}
         :window/sticky-note-meta {}

         ;; job to do when persistGraph is done on renderer
         :window/once-persist-done nil

         ;; job to do when graph is loaded on renderer
         :window/once-graph-ready nil}))

(defn set-state!
  [path value]
  (if (vector? path)
    (swap! state assoc-in path value)
    (swap! state assoc path value)))

(defn get-git-commit-seconds
  []
  (get-in @state [:config :git/auto-commit-seconds] 60))

(defn git-auto-commit-enabled?
  []
  ;; For backward compatibility, use negative logic
  (false? (get-in @state [:config :git/disable-auto-commit?] true)))

(defn git-commit-on-close-enabled?
  []
  (get-in @state [:config :git/commit-on-close?] false))

(defn get-window-graph-path
  "Get the path of the graph of a window (might be `nil`)"
  [window]
  (get (:window/graph @state) window))

(defn get-all-graph-paths
  "Get the paths of all graphs currently open in all windows."
  []
  (set (vals (:window/graph @state))))

(defn reseed-asset-roots!
  "Tell the assets:// handler which directories it may serve from.

   Three sources, all of them the user's own choice:
   - the dot-root plugins directory (`~/.logseq/plugins`), where marketplace
     theme plugins live and whose stylesheets the SDK loads over `assets://`
     (external/unpacked plugin roots are also checked in `js-utils`);
   - every graph currently open, which main learns first-hand in
     `set-current-graph!`;
   - the asset alias directories picked in Settings, which live in renderer
     storage and reach main over `:setAssetsAliasDirs`. They are mirrored into
     main's own configs.edn so the roots are known at startup, BEFORE the
     renderer gets a chance to push them -- otherwise the first render after a
     relaunch would race the seeding and an alias image would fail for no
     visible reason.

   Called on every change rather than diffed: the set is a handful of strings.
   Lives here rather than in electron.handler so electron.window can call it on
   close too -- handler already requires window, so window cannot require
   handler. See ASSETS_SCHEME_PRIVILEGES in utils.js for why this matters.

   ORDERING. At startup the graph set is empty, so only the plugins root and
   persisted alias dirs are seeded. Nothing races graph assets, and not by
   luck: the renderer sends :setCurrentGraph while frontend.state's ns
   initialises, and an asset request cannot be ISSUED until blocks render,
   which needs the graph's DB loaded over later IPC calls on the same ordered
   channel. If that ever changes, the symptom is a
   `Refused out-of-root assets:// url` warning right after launch -- which is
   why the refusal is logged rather than silent."
  []
  (let [plugins-root (.join node-path config/dot-root "plugins")
        roots (->> (concat [plugins-root]
                           (get-all-graph-paths)
                           (config/get-item :assets/alias-roots))
                   (filter string?)
                   (remove string/blank?)
                   (distinct))]
    (js-utils/seedAssetRoots (clj->js roots))))

(defn get-active-window-graph-path
  "Get the path of the graph of the currently focused window (might be `nil`)"
  []
  (let [windows (:window/graph @state)
        active-windows-pairs (filter (fn [[^js win _]] (.isFocused win)) windows)
        active-window-pair (first active-windows-pairs)
        path (second active-window-pair)]
    path))

(defn register-sticky-note!
  [window key graph-dir repo page-name]
  (swap! state (fn [s]
                 (-> s
                     (assoc-in [:window/sticky-notes key] window)
                     (assoc-in [:window/sticky-note-meta window]
                               {:key key
                                :graph-dir graph-dir
                                :repo repo
                                :page-name page-name
                                :pooled? false})))))

(defn put-pooled-sticky-note!
  [graph-dir window repo]
  (swap! state (fn [s]
                 (-> s
                     (assoc-in [:window/sticky-note-pool graph-dir] window)
                     (assoc-in [:window/sticky-note-meta window]
                               {:key nil
                                :graph-dir graph-dir
                                :repo repo
                                :page-name nil
                                :pooled? true})))))

(defn get-pooled-sticky-note
  [graph-dir]
  (get-in @state [:window/sticky-note-pool graph-dir]))

(defn pooled-sticky-note?
  [window]
  (boolean (get-in @state [:window/sticky-note-meta window :pooled?])))

(defn get-sticky-note-meta
  [window]
  (get-in @state [:window/sticky-note-meta window]))

(defn set-sticky-note-collapsed-state!
  [window collapsed? saved-height]
  (swap! state (fn [s]
                 (if (get-in s [:window/sticky-note-meta window])
                   (update-in s [:window/sticky-note-meta window]
                              assoc
                              :collapsed? (boolean collapsed?)
                              :saved-height saved-height)
                   s))))

(defn get-all-pooled-sticky-notes
  []
  (vec (vals (:window/sticky-note-pool @state))))

(defn take-pooled-sticky-note!
  [graph-dir]
  (let [win (get-pooled-sticky-note graph-dir)]
    (when win
      (swap! state medley/dissoc-in [:window/sticky-note-pool graph-dir])
      (when (not (.isDestroyed ^js win))
        win))))

(defn remove-pooled-sticky-note!
  [window]
  (swap! state (fn [s]
                 (let [dir (get-in s [:window/sticky-note-meta window :graph-dir])]
                   (if (and dir (= window (get-in s [:window/sticky-note-pool dir])))
                     (medley/dissoc-in s [:window/sticky-note-pool dir])
                     s)))))

(defn unregister-sticky-note!
  [window]
  (remove-pooled-sticky-note! window)
  (swap! state (fn [s]
                 (let [k (get-in s [:window/sticky-note-meta window :key])]
                   (cond-> (medley/dissoc-in s [:window/sticky-note-meta window])
                     (and k (= window (get-in s [:window/sticky-notes k])))
                     (medley/dissoc-in [:window/sticky-notes k]))))))

(defn get-sticky-note-window
  [key]
  (get-in @state [:window/sticky-notes key]))

(defn sticky-note-window?
  [window]
  (contains? (:window/sticky-note-meta @state) window))

(defn get-sticky-note-count
  []
  (count (remove (comp :pooled? val) (:window/sticky-note-meta @state))))

(defn update-sticky-note-page!
  [window new-key new-page-name]
  (swap! state (fn [s]
                 (if-let [meta (get-in s [:window/sticky-note-meta window])]
                   (let [old-key (:key meta)
                         occupant (get-in s [:window/sticky-notes new-key])
                         collision? (and occupant
                                         (not= occupant window)
                                         (not (.isDestroyed ^js occupant)))]
                     (-> s
                         (cond-> (and old-key (= window (get-in s [:window/sticky-notes old-key])))
                           (medley/dissoc-in [:window/sticky-notes old-key]))
                         (cond-> (not collision?)
                           (assoc-in [:window/sticky-notes new-key] window))
                         (assoc-in [:window/sticky-note-meta window]
                                   (assoc meta
                                          :key (if collision? nil new-key)
                                          :page-name new-page-name))))
                   s))))

(defn close-window!
  [window]
  (unregister-sticky-note! window)
  (swap! state medley/dissoc-in [:window/graph window]))
