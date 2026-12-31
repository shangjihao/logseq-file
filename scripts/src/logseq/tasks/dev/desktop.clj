(ns logseq.tasks.dev.desktop
  "Tasks for desktop (electron) development"
  (:require [babashka.tasks :refer [shell]]
            [babashka.fs :as fs]
            [logseq.tasks.util :as task-util]))

(defn watch
  "Watches environment to reload cljs, css and other assets"
  []
  (shell "pnpm electron-watch"))

(defn open-dev-electron-app
  "Opens dev-electron-app when watch process has built main.js and electron.js"
  []
  (let [start-time (java.time.Instant/now)
        ready? (fn []
                 (and (fs/exists? "static/js/main.js")
                      (fs/exists? "static/electron.js")
                      (task-util/file-modified-later-than? "static/js/main.js" start-time)
                      (task-util/file-modified-later-than? "static/electron.js" start-time)))]
    (loop [remaining 2000]
      (cond
        (ready?)
        (shell "pnpm dev-electron-app")

        (pos? remaining)
        (do
          (when (zero? (mod remaining 4))
            (println "Waiting for app to build..."))
          (Thread/sleep 500)
          (recur (dec remaining)))))))
