(ns frontend.sticky-note
  "Provides URL parameter parsing, route/shortcut guards, and Electron IPC
   actions for the desktop Sticky Note floating editor window."
  (:require [clojure.string :as string]
            [electron.ipc :as ipc]
            [frontend.util :as util]
            [promesa.core :as p]))

(def blocked-shortcut-ids
  "Global navigation, sidebar, and settings shortcut IDs suppressed in sticky-note mode."
  #{:go/search
    :go/search-in-page
    :go/journals
    :go/home
    :go/all-pages
    :go/graph-view
    :go/all-graphs
    :go/keyboard-shortcuts
    :go/tomorrow
    :go/next-journal
    :go/prev-journal
    :go/flashcards
    :go/backward
    :go/forward
    :ui/toggle-left-sidebar
    :ui/toggle-right-sidebar
    :ui/toggle-contents
    :ui/toggle-settings
    :ui/toggle-help
    :ui/goto-plugins
    :ui/install-plugins-from-file})

(defn parse-sticky-note-params
  "Parse URL query string for sticky-note window parameters.
   Returns {:sticky-note? true :standby? bool :repo <str> :page-name <str|nil>} or nil."
  [search-str]
  (when (and (string? search-str) (not (string/blank? search-str)))
    (try
      (let [params (js/URLSearchParams. search-str)
            sticky? (= "1" (.get params "sticky-note"))
            standby? (= "1" (.get params "standby"))
            page-name (.get params "page")
            has-page? (and (string? page-name) (not (string/blank? page-name)))
            repo (.get params "repo")]
        (when (and sticky? (or has-page? standby?))
          {:sticky-note? true
           :standby? (boolean (and standby? (not has-page?)))
           :repo (when (and (string? repo) (not (string/blank? repo))) repo)
           :page-name (when has-page? page-name)}))
      (catch :default _ nil))))

(defn parse-window-repo-param
  "Parse optional `repo` URL query parameter for opening a window on a specific graph."
  [search-str]
  (when (and (string? search-str) (not (string/blank? search-str)))
    (try
      (let [params (js/URLSearchParams. search-str)
            repo (.get params "repo")]
        (when (and (string? repo) (not (string/blank? repo)))
          repo))
      (catch :default _ nil))))

(defn current-window-sticky-note-params
  "Read sticky-note parameters from the current browser window location, if available."
  []
  (when (exists? js/window)
    (when-let [search (some-> js/window .-location .-search)]
      (parse-sticky-note-params search))))

(defn current-window-repo-param
  "Read optional `repo` URL parameter from the current browser window location, if available."
  []
  (when (exists? js/window)
    (when-let [search (some-> js/window .-location .-search)]
      (parse-window-repo-param search))))

(defn sticky-note-allowed-route?
  "Return true iff `route` (either a redirect map {:to ... :path-params ...}
   or a reitit match {:data {:name ...} :path-params ...}) targets the locked page."
  [locked-page-name route]
  (let [route-name (or (:to route) (get-in route [:data :name]))
        target-name (get-in route [:path-params :name])]
    (boolean
     (and (= :page route-name)
          (string? locked-page-name)
          (string? target-name)
          (= (util/page-name-sanity-lc locked-page-name)
             (util/page-name-sanity-lc target-name))))))

(defn shortcut-allowed?
  "Return true if `shortcut-id` should be allowed to execute."
  [sticky-note? shortcut-id]
  (or (not sticky-note?)
      (not (contains? blocked-shortcut-ids shortcut-id))))

(defn- run-after-flush!
  [flush-fn next-fn]
  (let [res (when flush-fn
              (try (flush-fn) (catch :default _ nil)))]
    (if (p/promise? res)
      (-> res
          (p/catch (fn [_] nil))
          (p/then (fn [_] (next-fn))))
      (next-fn))))

(defn open-sticky-note!
  "Flush active edits (if `flush-edit-fn` provided) and request Electron main process
   to open (or focus) a sticky note window for `page-name`."
  ([repo page-name]
   (open-sticky-note! repo page-name nil))
  ([repo page-name flush-edit-fn]
   (when (and (util/electron?) (string? page-name) (not (string/blank? page-name)))
     (run-after-flush!
      flush-edit-fn
      #(ipc/ipc "openStickyNoteWindow" repo page-name)))))

(defn open-in-app!
  "Flush active edits (if `flush-edit-fn` provided), focus the main app window on `repo`,
   navigate to `page-name`, and close this sticky note."
  ([repo page-name]
   (open-in-app! repo page-name nil))
  ([repo page-name flush-edit-fn]
   (when (and (util/electron?) (string? page-name) (not (string/blank? page-name)))
     (run-after-flush!
      flush-edit-fn
      #(ipc/ipc "stickyNoteOpenInApp" repo page-name)))))

(defn toggle-always-on-top!
  "Toggle Electron always-on-top for the current sticky note window and invoke `on-result`."
  [currently-pinned? on-result]
  (when (util/electron?)
    (let [next-state (not (boolean currently-pinned?))]
      (-> (ipc/ipc "stickyNoteSetAlwaysOnTop" next-state)
          (p/then (fn [result]
                    (when on-result
                      (on-result (if (boolean? result) result next-state)))))))))

(defn toggle-collapsed!
  "Toggle Electron window-shade collapse for the current sticky note window and invoke `on-result`."
  [currently-collapsed? on-result]
  (when (util/electron?)
    (let [next-state (not (boolean currently-collapsed?))]
      (-> (ipc/ipc "stickyNoteToggleCollapsed" next-state)
          (p/then (fn [result]
                    (when on-result
                      (on-result (if (boolean? result) result next-state)))))))))

(defn set-position!
  "Move the current sticky note window to screen coordinates `[x y]`."
  [x y]
  (when (and (util/electron?) (number? x) (number? y))
    (ipc/ipc "stickyNoteSetPosition" (js/Math.round x) (js/Math.round y))))

(defn close-sticky-note!
  "Flush active edits (if `flush-edit-fn` provided) and close the sticky note window."
  ([] (close-sticky-note! nil))
  ([flush-edit-fn]
   (run-after-flush!
    flush-edit-fn
    #(when (util/electron?)
       (ipc/ipc "window-close")))))

(defn notify-page-renamed!
  "Notify Electron main process that the locked sticky note page was renamed."
  [repo old-page-name new-page-name]
  (when (and (util/electron?) old-page-name new-page-name)
    (ipc/ipc "stickyNoteUpdatePageName" repo old-page-name new-page-name)))
