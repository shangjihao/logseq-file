(ns frontend.fs.timestamp-test
  (:require [cljs.test :refer [deftest is testing]]
            [frontend.fs.timestamp :as fs-ts]))

(deftest normalize-timestamp-test
  (testing "accepts positive numbers and floors floats"
    (is (= 1700000000000 (fs-ts/normalize-timestamp 1700000000000)))
    (is (= 1700000000123 (fs-ts/normalize-timestamp 1700000000123.7))))
  (testing "accepts valid positive js/Date"
    (is (= 1700000000000 (fs-ts/normalize-timestamp (js/Date. 1700000000000)))))
  (testing "rejects zero, negative, NaN, invalid Date, nil, and non-numeric values"
    (is (nil? (fs-ts/normalize-timestamp nil)))
    (is (nil? (fs-ts/normalize-timestamp 0)))
    (is (nil? (fs-ts/normalize-timestamp -100)))
    (is (nil? (fs-ts/normalize-timestamp js/NaN)))
    (is (nil? (fs-ts/normalize-timestamp js/Infinity)))
    (is (nil? (fs-ts/normalize-timestamp (js/Date. 0))))
    (is (nil? (fs-ts/normalize-timestamp (js/Date. "invalid"))))
    (is (nil? (fs-ts/normalize-timestamp "1700000000000")))))

(deftest stat->timestamps-test
  (testing "Electron CLJS stat map with birthtimeMs and mtimeMs"
    (is (= {:file/created-at 1700000000000
            :file/last-modified-at 1700000500000}
           (fs-ts/stat->timestamps {:birthtimeMs 1700000000000.4
                                    :mtimeMs 1700000500000.9}))))
  (testing "Electron CLJS stat map with js/Date fields"
    (is (= {:file/created-at 1700000000000
            :file/last-modified-at 1700000500000}
           (fs-ts/stat->timestamps {:birthtime (js/Date. 1700000000000)
                                    :mtime (js/Date. 1700000500000)}))))
  (testing "Linux stat where birthtimeMs is 0 falls back to mtime"
    (is (= {:file/created-at 1700000500000
            :file/last-modified-at 1700000500000}
           (fs-ts/stat->timestamps {:birthtimeMs 0
                                    :birthtime (js/Date. 0)
                                    :mtimeMs 1700000500000}))))
  (testing "Web/Capacitor stat with only mtime or JS object lastModified"
    (is (= {:file/created-at 1700000500000
            :file/last-modified-at 1700000500000}
           (fs-ts/stat->timestamps {:mtime 1700000500000})))
    (is (= {:file/created-at 1700000500000
            :file/last-modified-at 1700000500000}
           (fs-ts/stat->timestamps {:last-modified-at 1700000500000})))
    (is (= {:file/created-at 1700000500000
            :file/last-modified-at 1700000500000}
           (fs-ts/stat->timestamps #js {:lastModified 1700000500000})))
    (is (= {:file/created-at 1700000000000
            :file/last-modified-at 1700000500000}
           (fs-ts/stat->timestamps #js {:birthtimeMs 1700000000000
                                        :mtimeMs 1700000500000}))))
  (testing "nil stat returns nil timestamps"
    (is (= {:file/created-at nil
            :file/last-modified-at nil}
           (fs-ts/stat->timestamps nil)))))
