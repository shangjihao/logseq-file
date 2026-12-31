(ns electron.window
  (:require ["electron-window-state" :as windowStateKeeper]
            [electron.utils :refer [mac? win32? linux? dev? open] :as utils]
            [electron.configs :as cfgs]
            [electron.context-menu :as context-menu]
            [electron.logger :as logger]
            ["electron" :refer [BrowserWindow app session shell] :as electron]
            ["path" :as node-path]
            ["url" :as URL]
            [electron.state :as state]
            ["/electron/utils" :as js-utils]
            [cljs-bean.core :as bean]
            [clojure.core.async :as async]
            [clojure.string :as string]))

(defonce *quitting? (atom false))

(def ^:private persist-dbs-timeout-ms
  "How long close-handler waits for the renderer to confirm the graph cache was saved
  before closing the window regardless. Generous enough for a large graph to serialize,
  short enough that a user never faces a window that simply refuses to close."
  10000)

(def MAIN_WINDOW_ENTRY (if dev?
                         ;"http://localhost:3001"
                         ;; Loading the renderer through Logseq's privileged
                         ;; scheme keeps the parent origin non-opaque for
                         ;; plugin iframe postMessage handshakes (Electron 40+).
                         "lsp://logseq.com/index.html"
                         "lsp://logseq.com/electron.html"))

(defn create-main-window!
  ([]
   (create-main-window! MAIN_WINDOW_ENTRY nil))
  ([url]
   (create-main-window! url nil))
  ([url opts]
   (let [win-state (windowStateKeeper (clj->js {:defaultWidth 980 :defaultHeight 700}))
         native-titlebar? (cfgs/get-item :window/native-titlebar?)
         win-opts  (cond->
                    {:backgroundColor      "#fff" ; SEE https://www.electronjs.org/docs/latest/faq#the-font-looks-blurry-what-is-this-and-what-can-i-do
                     :width                (.-width win-state)
                     :height               (.-height win-state)
                     :frame                (or mac? native-titlebar?)
                     :titleBarStyle        "hiddenInset"
                     :trafficLightPosition {:x 16 :y 16}
                     :autoHideMenuBar      (not mac?)
                     :show                 false
                     :webPreferences
                     {:plugins                 true        ; pdf
                      :nodeIntegration         false
                      :nodeIntegrationInWorker false
                      :nativeWindowOpen        true
                      :sandbox                 false
                      :webSecurity             (not dev?)
                      :contextIsolation        true
                      :spellcheck              ((fnil identity true) (cfgs/get-item :spell-check))
                       ;; Remove OverlayScrollbars and transition `.scrollbar-spacing`
                       ;; to use `scollbar-gutter` after the feature is implemented in browsers.
                      :enableBlinkFeatures     'OverlayScrollbars'
                      :preload                 (node-path/join js/__dirname "js/preload.js")}}

                     (seq opts)
                     (merge opts)

                     linux?
                     (assoc :icon (node-path/join js/__dirname "icons/logseq.png")))
         win       (BrowserWindow. (clj->js win-opts))]
     (.onBeforeSendHeaders (.. session -defaultSession -webRequest)
                           (clj->js {:urls (array "*://*.youtube.com/*")})
                           (fn [^js details callback]
                             (let [requestHeaders (.-requestHeaders details)
                                   headers (-> (bean/->clj requestHeaders)
                                               (dissoc :Cookie :cookie)
                                               (assoc :Referrer-Policy "strict-origin-when-cross-origin'"
                                                      :referer "https://logseq.com"))]
                               (callback (bean/->js
                                          {:cancel         false
                                           :requestHeaders headers})))))
     (.loadURL win url)
     ;;(when dev? (.. win -webContents (openDevTools)))
     win)))

(defn get-all-windows
  []
  (.getAllWindows BrowserWindow))

(defn destroy-window!
  [^js win]
  (.destroy win))

(defn close-handler
  [^js win close-watcher-f e]
  (.preventDefault e)
  (when-let [dir (state/get-window-graph-path win)]
    (close-watcher-f win dir))
  (state/close-window! win)
  ;; The closed window's graph directory is no longer an assets:// root.
  (state/reseed-asset-roots!)
  (let [web-contents (. win -webContents)]
    (.send web-contents "persist-zoom-level" (.getZoomLevel web-contents))
    (.send web-contents "persistent-dbs"))
  (async/go
    ;; This runs after (.preventDefault e), so the window is already committed to not
    ;; closing on its own. A bare <! here means any renderer that never answers -- because
    ;; the save threw, or the renderer is wedged -- leaves the window permanently
    ;; unclosable, with no message to the user. Time the wait out and close regardless:
    ;; the graph's files on disk are the source of truth, the transit blob is a cache.
    (let [timeout-ch (async/timeout persist-dbs-timeout-ms)
          [_ port]   (async/alts! [state/persistent-dbs-chan timeout-ch])]
      (when (identical? port timeout-ch)
        (logger/error "Timed out after" persist-dbs-timeout-ms
                      "ms waiting for the graph cache to be saved. Closing the window anyway; the next startup will re-index."))
      (destroy-window! win)
      (when @*quitting?
        (async/put! state/persistent-dbs-chan true)))))

(defn on-close-actions!
  ;; TODO merge with the on close in core
  [^js win close-watcher-f] ;; injected watcher related func
  (.on win "close" (fn [e] (close-handler win close-watcher-f e))))

(defn switch-to-window!
  [^js win]
  (when (.isMinimized ^object win)
    (.restore win))
  (when-not (.isVisible win)
    (.show win))
  ;; Ref: https://github.com/electron/electron/issues/8734
  (.setVisibleOnAllWorkspaces win true)
  (.focus win)
  (.setVisibleOnAllWorkspaces win false))

(defn position-sticky-note-window!
  [^js win]
  (when (and win (not (.isDestroyed win)))
    (let [offset  (* 28 (mod (state/get-sticky-note-count) 8))
          focused (.getFocusedWindow BrowserWindow)]
      (when (and focused (not (.isDestroyed focused)) (not= focused win))
        (let [bounds (.getBounds focused)]
          (.setPosition win (+ (.-x bounds) 40 offset) (+ (.-y bounds) 40 offset)))))))

(defn create-sticky-note-window!
  [repo page-name]
  (let [url        (js-utils/buildStickyNoteUrl MAIN_WINDOW_ENTRY repo page-name)
        offset     (* 28 (mod (state/get-sticky-note-count) 8))
        focused    (.getFocusedWindow BrowserWindow)
        pos-opts   (when (and focused (not (.isDestroyed focused)))
                     (let [bounds (.getBounds focused)]
                       {:x (+ (.-x bounds) 40 offset)
                        :y (+ (.-y bounds) 40 offset)}))
        win-opts   (cond->
                    {:backgroundColor "#fff"
                     :width           460
                     :height          580
                     :minWidth        320
                     :minHeight       280
                     :frame           false
                     :maximizable     false
                     :fullscreenable  false
                     :autoHideMenuBar true
                     :show            false
                     :webPreferences
                     {:plugins                 true
                      :nodeIntegration         false
                      :nodeIntegrationInWorker false
                      :nativeWindowOpen        true
                      :sandbox                 false
                      :webSecurity             (not dev?)
                      :contextIsolation        true
                      :spellcheck              ((fnil identity true) (cfgs/get-item :spell-check))
                      :enableBlinkFeatures     'OverlayScrollbars'
                      :preload                 (node-path/join js/__dirname "js/preload.js")}}

                     pos-opts
                     (merge pos-opts)

                     linux?
                     (assoc :icon (node-path/join js/__dirname "icons/logseq.png")))
        win        (BrowserWindow. (clj->js win-opts))]
    (.loadURL win url)
    win))

(defn get-graph-all-windows
  [graph-path] ;; graph-path == dir
  (->> (group-by second (:window/graph @state/state))
       (#(get % graph-path))
       (map first)))

(defn get-graph-active-windows
  [graph-path]
  (->> (get-graph-all-windows graph-path)
       (remove (fn [^js window]
                 (or (nil? window)
                     (.isDestroyed window)
                     (state/pooled-sticky-note? window))))))

(defn get-graph-main-windows
  [graph-path]
  (->> (get-graph-all-windows graph-path)
       (filter (fn [^js window]
                 (and window
                      (not (.isDestroyed window))
                      (not (state/sticky-note-window? window)))))))

(defn- cleanup-and-destroy-sticky-note!
  [^js win close-watcher-f]
  (when-let [dir (state/get-window-graph-path win)]
    (close-watcher-f win dir))
  (state/close-window! win)
  (state/reseed-asset-roots!)
  (when (and win (not (.isDestroyed win)))
    (destroy-window! win)))

(defn destroy-graph-pooled-sticky-note!
  [graph-path close-watcher-f]
  (when-let [^js win (state/take-pooled-sticky-note! graph-path)]
    (cleanup-and-destroy-sticky-note! win close-watcher-f)))

(defn destroy-pooled-sticky-notes!
  [close-watcher-f]
  (doseq [^js win (state/get-all-pooled-sticky-notes)]
    (cleanup-and-destroy-sticky-note! win close-watcher-f)))

(defn set-sticky-note-collapsed!
  [^js win collapse?]
  (when (and win (not (.isDestroyed win)))
    (let [bounds (.getBounds win)
          {:keys [saved-height]} (state/get-sticky-note-meta win)
          ^js next (js-utils/computeStickyNoteCollapseTransition
                    #js {:width       (.-width bounds)
                         :height      (.-height bounds)
                         :savedHeight saved-height
                         :collapse    (boolean collapse?)})]
      (.setMinimumSize win (.-minWidth next) (.-minHeight next))
      (.setBounds win #js {:x      (.-x bounds)
                           :y      (.-y bounds)
                           :width  (.-width next)
                           :height (.-height next)})
      (state/set-sticky-note-collapsed-state! win (.-collapsed next) (.-savedHeight next))
      (boolean (.-collapsed next)))))

(defn sticky-note-close-handler
  "Fast close handler for sticky note windows: hides immediately (0ms perceived close),
   skips full-graph persist-db!, flushes the active page, and recycles up to 1 idle
   window per graph into the pre-warmed pool for instant reopen."
  [^js win close-watcher-f e]
  (.preventDefault e)
  (if @*quitting?
    (cleanup-and-destroy-sticky-note! win close-watcher-f)
    (let [{:keys [graph-dir repo collapsed?]} (state/get-sticky-note-meta win)
          dir (or graph-dir (state/get-window-graph-path win))
          web-contents (.-webContents win)]
      (when (and win (not (.isDestroyed win)))
        (.hide win)
        (.setAlwaysOnTop win false)
        (when collapsed?
          (set-sticky-note-collapsed! win false)))
      (when (and web-contents (not (.isDestroyed web-contents)))
        (.send web-contents "stickyNoteFlush"))
      (state/unregister-sticky-note! win)
      (let [existing-pooled (when dir (state/get-pooled-sticky-note dir))
            can-recycle?    (and dir
                                 (or (nil? existing-pooled)
                                     (.isDestroyed ^js existing-pooled))
                                 (seq (get-graph-main-windows dir)))]
        (if can-recycle?
          (do
            (state/put-pooled-sticky-note! dir win repo)
            (when (and web-contents (not (.isDestroyed web-contents)))
              (.send web-contents "stickyNoteEnterStandby")))
          (js/setTimeout #(cleanup-and-destroy-sticky-note! win close-watcher-f) 150))))))

(defn on-sticky-note-close-actions!
  [^js win close-watcher-f]
  (.on win "close" (fn [e] (sticky-note-close-handler win close-watcher-f e))))

(defn get-graph-other-windows
  [^js win dir]
  (let [win-id (when (and win (not (.isDestroyed win)))
                 (.-id win))]
    (->> (get-graph-all-windows dir)
         (filter (fn [^js window]
                   (and window
                        (not (.isDestroyed window))
                        (or (nil? win-id)
                            (not= win-id (.-id window)))))))))

(defn graph-has-other-windows? [win dir]
  (boolean (seq (get-graph-other-windows win dir))))

(defn- open-default-app!
  [url default-open]
  (let [URL (.-URL URL)
        parsed-url (try (URL. url) (catch :default _ nil))]
    (if (and parsed-url (contains? #{"https:" "http:" "mailto:"} (.-protocol parsed-url)))
      (.openExternal shell url)
      (when default-open (default-open url)))))

(defn setup-window-listeners!
  [^js win]
  (when win
    (let [web-contents (. win -webContents)
          open-external!
          (fn [url]
            (let [url (if (string/starts-with? url "file:")
                        (utils/safe-decode-uri-component url) url)
                  url (if-not win32? (string/replace url "file://" "") url)]
              (logger/info "new-window" url)
              (if (some #(string/includes?
                          (.normalize node-path url)
                          (.join node-path (. app getAppPath) %))
                        ["index.html" "electron.html"])
                (logger/info "pass-window" url)
                (open-default-app! url open))))

          will-navigate-handler
          (fn [e url]
            (.preventDefault e)
            (open-default-app! url open))

          context-menu-handler
          (context-menu/setup-context-menu! win)

          window-open-handler
          (fn [^js details]
            (let [url         (.-url details)
                  fullscreen? (.isFullScreen win)
                  features    (string/split (.-features details) ",")
                  features    (when (seq features)
                                (reduce (fn [a b]
                                          (let [[k v] (string/split b "=")]
                                            (if (string? v)
                                              (assoc a (keyword k) (parse-long (string/trim v)))
                                              a))) {} features))]
              (-> (if (= url "about:blank")
                    (merge {:action "allow"
                            :overrideBrowserWindowOptions
                            {:frame                true
                             :titleBarStyle        "default"
                             :trafficLightPosition {:x 16 :y 16}
                             :autoHideMenuBar      (not mac?)
                             :fullscreenable       (not fullscreen?)
                             :webPreferences
                             {:plugins          true
                              :nodeIntegration  false
                              :webSecurity      (not dev?)
                              :preload          (node-path/join js/__dirname "js/preload.js")
                              :nativeWindowOpen true}}}
                           features)
                    (do (open-external! url) {:action "deny"}))
                  (bean/->js))))]

      (doto web-contents
        (.on "will-navigate" will-navigate-handler)
        (.on "did-start-navigation" #(.send web-contents "persist-zoom-level" (.getZoomLevel web-contents)))
        (.on "page-title-updated" #(.send web-contents "restore-zoom-level"))
        (.setWindowOpenHandler window-open-handler))

      (doto win
        (.on "enter-full-screen" #(.send web-contents "full-screen" "enter"))
        (.on "leave-full-screen" #(.send web-contents "full-screen" "leave"))
        (.on "maximize" #(.send web-contents "maximize" true))
        (.on "unmaximize" #(.send web-contents "maximize" false)))

      ;; clear
      (fn []
        (doto web-contents
          (.off "context-menu" context-menu-handler)
          (.off "will-navigate" will-navigate-handler))

        (.off win "enter-full-screen")
        (.off win "leave-full-screen")))
    #()))
