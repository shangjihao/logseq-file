(ns logseq.common.config
  "This ns provides common fns related to user config"
  (:require [clojure.string :as string]))

(defn- hidden?
  [path patterns]
  (when (string? path)
    (let [path (if (= \/ (first path))
                 (subs path 1)
                 path)]
      (some (fn [pattern]
              (when (and (string? pattern)
                         (not (string/blank? pattern)))
                (let [pattern (if (not= \/ (first pattern))
                                (str "/" pattern)
                                pattern)]
                  (string/starts-with? (str "/" path) pattern))))
            patterns))))

(defn hidden-path?
  "Returns truthy if path matches any pattern specified by :hidden config"
  [path config]
  (when-let [patterns (seq (:hidden config))]
    (hidden? path patterns)))

(defn remove-hidden-files
  "Removes files that match a pattern specified by :hidden config"
  [files config get-path-fn]
  (if-let [patterns (seq (:hidden config))]
    (remove (fn [file]
              (let [path (get-path-fn file)]
                (hidden? path patterns))) files)
    files))