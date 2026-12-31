(ns frontend.fs.timestamp
  "Helpers for normalizing filesystem stat timestamps into integer milliseconds."
  (:require [goog.object :as gobj]))

(defn normalize-timestamp
  "Normalize a timestamp value (number or js/Date) to a positive integer
   millisecond epoch value, or nil if missing/invalid/non-positive."
  [v]
  (cond
    (number? v)
    (when (and (js/Number.isFinite v) (pos? v))
      (js/Math.floor v))

    (instance? js/Date v)
    (let [ms (.getTime v)]
      (when (and (js/Number.isFinite ms) (pos? ms))
        (js/Math.floor ms)))

    :else
    nil))

(defn- read-stat-field
  [stat k js-k]
  (if (map? stat)
    (get stat k)
    (when (some? stat)
      (gobj/get stat js-k))))

(defn stat->timestamps
  "Extract normalized {:file/created-at :file/last-modified-at} integer ms
   timestamps from a CLJS stat map or JS stat/File object.
   Falls back :file/created-at to :file/last-modified-at when birthtime is
   unavailable or non-positive."
  [stat]
  (let [mtime (or (normalize-timestamp (read-stat-field stat :mtimeMs "mtimeMs"))
                  (normalize-timestamp (read-stat-field stat :mtime "mtime"))
                  (normalize-timestamp (read-stat-field stat :last-modified-at "last-modified-at"))
                  (normalize-timestamp (read-stat-field stat :lastModified "lastModified")))
        birthtime (or (normalize-timestamp (read-stat-field stat :birthtimeMs "birthtimeMs"))
                      (normalize-timestamp (read-stat-field stat :birthtime "birthtime")))]
    {:file/created-at (or birthtime mtime)
     :file/last-modified-at mtime}))
