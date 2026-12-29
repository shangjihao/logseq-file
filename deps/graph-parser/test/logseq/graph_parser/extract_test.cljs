(ns logseq.graph-parser.extract-test
  (:require [cljs.test :refer [deftest is are testing]]
            [datascript.core :as d]
            [logseq.db.schema :as schema]
            [logseq.graph-parser :as graph-parser]
            [logseq.graph-parser.extract :as extract]
            [clojure.pprint :as pprint]))

(defn- extract
  [text]
  (let [{:keys [blocks]} (extract/extract "a.md" text {:block-pattern "-"})
        lefts (map (juxt :block/parent :block/left) blocks)]
    (if (not= (count lefts) (count (distinct lefts)))
      (do
        (pprint/pprint (map (fn [x] (select-keys x [:block/uuid :block/level :block/content :block/left])) blocks))
        (throw (js/Error. ":block/parent && :block/left conflicts")))
      (mapv :block/content blocks))))

(defn- extract-title [file text]
  (-> (extract/extract file text {}) :pages first :block/properties :title))

(deftest extract-blocks-for-headings
  (is (= ["a" "b" "c"]
         (extract
          "- a
  - b
    - c")))

  (is (= ["## hello" "world" "nice" "nice" "bingo" "world"]
         (extract "## hello
    - world
      - nice
        - nice
      - bingo
      - world")))

  (is (= ["# a" "## b" "### c" "#### d" "### e" "f" "g" "h" "i" "j"]
       (extract "# a
## b
### c
#### d
### e
- f
  - g
    - h
  - i
- j"))))

(deftest parse-page-title
  (is (= nil
         (extract-title "foo.org" "")))
  (is (= "Howdy"
         (extract-title "foo.org" "#+title: Howdy")))
  (is (= "Howdy"
         (extract-title "foo.org" "#+TITLE: Howdy")))
  (is (= "Howdy"
         (extract-title "foo.org" "#+TiTlE: Howdy")))
  (is (= "diagram/abcdef"
         (extract-title "foo.org" ":PROPERTIES:
:ID:       72289d9a-eb2f-427b-ad97-b605a4b8c59b
:END:
#+TITLE: diagram/abcdef")))
  (is (= "diagram/abcdef"
         (extract-title "foo.org" ":PROPERTIES:
:ID:       72289d9a-eb2f-427b-ad97-b605a4b8c59b
:END:
#+title: diagram/abcdef")))
)

(deftest extract-blocks-with-property-pages-config
  (are [extract-args expected-refs]
       (= expected-refs
          (->> (apply extract/extract extract-args)
               :blocks
               (mapcat #(->> % :block/refs (map :block/name)))
               set))

       ["a.md" "foo:: #bar\nbaz:: #bing" {:block-pattern "-" :user-config {:property-pages/enabled? true}}]
       #{"bar" "bing" "foo" "baz"}

       ["a.md" "foo:: #bar\nbaz:: #bing" {:block-pattern "-" :user-config {:property-pages/enabled? false}}]
       #{"bar" "bing"}))

(deftest test-regression-1902
  (is (= ["line1" "line2" "line3" "line4"]
         (extract
          "- line1
    - line2
      - line3
     - line4"))))

(def foo-edn
  "Example exported whiteboard page as an edn exportable."
  '{:blocks
    ({:block/content "foo content a",
      :block/format :markdown},
     {:block/content "foo content b",
      :block/format :markdown}),
    :pages
    ({:block/format :markdown,
      :block/original-name "Foo"
      :block/properties {:title "my whiteboard foo"}})})

(deftest test-extract-whiteboard-edn
  (let [{:keys [pages blocks]} (extract/extract-whiteboard-edn "/whiteboards/foo.edn" (pr-str foo-edn) {})
        page (first pages)]
    (is (= (get-in page [:block/file :file/path]) "/whiteboards/foo.edn"))
    (is (= (:block/name page) "foo"))
    (is (= (:block/type page) "whiteboard"))
    (is (= (:block/original-name page) "Foo"))
    (is (every? #(= (:block/parent %) {:block/name "foo"}) blocks))))

(deftest extract-page-uses-file-timestamps
  (let [created-at 1700000000000
        updated-at 1700000500000
        {:keys [pages]} (extract/extract "pages/foo.md" "- hello [[Bar]]"
                                         {:block-pattern "-"
                                          :file/created-at created-at
                                          :file/last-modified-at updated-at})
        by-name (into {} (map (juxt :block/name identity)) pages)
        foo-page (get by-name "foo")
        bar-page (get by-name "bar")]
    (testing "file-backed page uses filesystem timestamps"
      (is (= created-at (:block/created-at foo-page)))
      (is (= updated-at (:block/updated-at foo-page))))
    (testing "ref-only page keeps index-time timestamps"
      (is (pos-int? (:block/created-at bar-page)))
      (is (pos-int? (:block/updated-at bar-page)))
      (is (not= created-at (:block/created-at bar-page))))))

(deftest extract-page-overrides-existing-ref-page-timestamps
  (let [conn (d/create-conn schema/schema)
        _ (d/transact! conn [{:block/name "foo"
                              :block/original-name "Foo"
                              :block/created-at 1800000000000
                              :block/updated-at 1800000000000}])
        created-at 1700000000000
        updated-at 1700000500000
        {:keys [pages]} (extract/extract "pages/foo.md" "- body"
                                         {:block-pattern "-"
                                          :db @conn
                                          :file/created-at created-at
                                          :file/last-modified-at updated-at})
        foo-page (first (filter #(= "foo" (:block/name %)) pages))]
    (is (= created-at (:block/created-at foo-page)))
    (is (= updated-at (:block/updated-at foo-page)))))

(deftest extract-whiteboard-uses-file-timestamps
  (let [created-at 1700000000000
        updated-at 1700000500000
        {:keys [pages]} (extract/extract-whiteboard-edn "/whiteboards/foo.edn"
                                                        (pr-str foo-edn)
                                                        {:file/created-at created-at
                                                         :file/last-modified-at updated-at})
        page (first pages)]
    (is (= created-at (:block/created-at page)))
    (is (= updated-at (:block/updated-at page)))))

(deftest parse-file-sets-file-and-page-timestamps
  (let [conn (d/create-conn schema/schema)
        created-at 1700000000000
        updated-at 1700000500000]
    (graph-parser/parse-file conn "pages/foo.md" "- hello"
                   {:file/created-at created-at
                    :file/last-modified-at updated-at})
    (let [page (d/entity @conn [:block/name "foo"])
          file (d/entity @conn [:file/path "pages/foo.md"])]
      (is (= created-at (:block/created-at page)))
      (is (= updated-at (:block/updated-at page)))
      (is (= created-at (:file/created-at file)))
      (is (= updated-at (:file/last-modified-at file))))
    (testing "omitting file timestamps falls back to current time for new file"
      (graph-parser/parse-file conn "pages/bar.md" "- world" {})
      (let [file (d/entity @conn [:file/path "pages/bar.md"])
            page (d/entity @conn [:block/name "bar"])]
        (is (pos-int? (:file/created-at file)))
        (is (pos-int? (:block/created-at page)))
        (is (pos-int? (:block/updated-at page)))))))

(deftest parse-file-self-referencing-page-keeps-file-timestamps
  (let [conn (d/create-conn schema/schema)
        created-at 1700000000000
        updated-at 1700000500000]
    (graph-parser/parse-file conn "pages/foo.md" "- see [[Foo]]"
                             {:file/created-at created-at
                              :file/last-modified-at updated-at})
    (let [page (d/entity @conn [:block/name "foo"])]
      (is (= created-at (:block/created-at page)))
      (is (= updated-at (:block/updated-at page))))))
