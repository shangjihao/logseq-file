(ns frontend.handler.page-test
  ;; namespace local config for private function tests
  {:clj-kondo/config {:linters {:private-call {:level :off}}}}
  (:require [cljs.test :refer [deftest are testing is use-fixtures]]
            [clojure.string :as string]
            [frontend.db :as db]
            [frontend.handler.page :as page-handler]
            [frontend.handler.route :as route-handler]
            [frontend.handler.ui :as ui-handler]
            [frontend.modules.outliner.file :as outliner-file]
            [frontend.state :as state]
            [frontend.test.helper :as test-helper :refer [load-test-files]]
            [frontend.util :as util]))

(use-fixtures :each
  {:before (fn []
             (state/set-current-repo! test-helper/test-db)
             (test-helper/start-test-db!))
   :after (fn []
            (state/set-current-repo! nil)
            (test-helper/destroy-test-db!))})

(defn- replace-page-ref!
  [content old-name new-name]
  (let [[original-old-name original-new-name] (map string/trim [old-name new-name])
        [old-ref new-ref] (map #(util/format "[[%s]]" %) [old-name new-name])
        [old-name new-name] (map #(if (string/includes? % "/")
                                    (string/replace % "/" ".")
                                    %)
                                 [original-old-name original-new-name])
        old-org-ref (re-find
                     (re-pattern
                      (util/format
                       "\\[\\[file:\\.*/.*%s\\.org\\]\\[(.*?)\\]\\]" old-name))
                     content)]
    (-> (if old-org-ref
          (let [[old-full-ref old-label] old-org-ref
                new-label (if (= old-label original-old-name)
                            original-new-name
                            old-label)
                new-full-ref (-> (string/replace old-full-ref old-name new-name)
                                 (string/replace (str "[" old-label "]")
                                                 (str "[" new-label "]")))]
            (string/replace content old-full-ref new-full-ref))
          content)
        (string/replace old-ref new-ref))))

(defn- replace-old-page!
  [content old-name new-name]
  (when (and (string? content) (string? old-name) (string? new-name))
    (-> content
        (replace-page-ref! old-name new-name)
        (page-handler/replace-tag-ref! old-name new-name))))

(deftest test-replace-page-ref!
  (are [x y] (= (let [[content old-name new-name] x]
                  (replace-page-ref! content old-name new-name))
                y)
    ["bla [[foo]] bla" "foo" "bar"] "bla [[bar]] bla"

    ["bla [[logseq/foo]] bla" "logseq/foo" "logseq/bar"] "bla [[logseq/bar]] bla"

    ["bla [[file:./foo.org][foo]] bla" "foo" "bar"]
    "bla [[file:./bar.org][bar]] bla"
    
    ["bla [[file:./logseq.foo.org][logseq/foo]] bla" "logseq/foo" "logseq/bar"]
    "bla [[file:./logseq.bar.org][logseq/bar]] bla"

    ["bla [[file:../pages/logseq.foo.org][logseq/foo]] bla" "logseq/foo" "logseq/bar"]
    "bla [[file:../pages/logseq.bar.org][logseq/bar]] bla"

    ["bla [[file:./pages/logseq.foo.org][logseq/foo]] bla" "logseq/foo" "logseq/bar"]
    "bla [[file:./pages/logseq.bar.org][logseq/bar]] bla"

    ["bla [[file:./pages/logseq.foo.org][logseq/foo]] bla [[logseq/foo]]" "logseq/foo" "logseq/bar"]
    "bla [[file:./pages/logseq.bar.org][logseq/bar]] bla [[logseq/bar]]"

    ["bla [[file:./pages/logseq.foo.org][don't change this label]] bla [[logseq/foo]]" "logseq/foo" "logseq/bar"]
    "bla [[file:./pages/logseq.bar.org][don't change this label]] bla [[logseq/bar]]"))

(deftest test-replace-tag-ref!
  (are [x y] (= (let [[content old-name new-name] x]
                  (page-handler/replace-tag-ref! content old-name new-name))
                y)
    ["#foo" "foo" "bar"] "#bar"
    ["#foo" "foo" "new bar"] "#[[new bar]]"

    ["bla #foo bla" "foo" "bar"] "bla #bar bla"
    ["bla #foo bla" "foo" "new bar"] "bla #[[new bar]] bla"

    ["bla #foo" "foo" "bar"] "bla #bar"
    ["bla #foo" "foo" "new bar"] "bla #[[new bar]]"

    ["#foo #foobar" "foo" "bar"]
    "#bar #foobar"

    ["#foo #foobar bar#foo #foo" "foo" "bar"]
    "#bar #foobar bar#foo #bar"

    ["#foo #foobar bar#foo #foo,," "foo" "bar"]
    "#bar #foobar bar#foo #bar,,"

    ["#foo #foobar bar#foo #foo #foo ball" "foo" "bar"]
    "#bar #foobar bar#foo #bar #bar ball"

    ["#foo #foobar bar#foo #foo\t#foo ball" "foo" "bar"]
    "#bar #foobar bar#foo #bar\t#bar ball"

    ["#foo #foobar bar#foo #foo" "foo" "new bar"]
    "#[[new bar]] #foobar bar#foo #[[new bar]]"

    ["#logseq/foo #logseq/foobar bar#logseq/foo #logseq/foo" "logseq/foo" "logseq/bar"]
    "#logseq/bar #logseq/foobar bar#logseq/foo #logseq/bar"

    ;; #6451
    ["#中文" "中文" "中文2"] "#中文2"
    ["#2中文" "2中文" "中文234"] "#中文234"
    ["#2中文2" "2中文2" "中文1999"] "#中文1999"
    ["#2中文,SLKDF" "2中文" "中文1999"] "#2中文,SLKDF"
    ["#2中文, SLKDF" "2中文" "中文1999"] "#中文1999, SLKDF"
    ["#2中文看来减肥了" "2中文" "中文1999"] "#2中文看来减肥了"
    ["两份健康 #2中文 看来减肥了" "2中文" "中文1999"] "两份健康 #中文1999 看来减肥了"
    ["sdaflk  #2中文   看asdf了" "2中文" "中文1999"] "sdaflk  #中文1999   看asdf了"
    ["sdaflk  #2中文" "2中文" "中文1999"] "sdaflk  #中文1999"))

(deftest test-replace-old-page!
  (are [x y] (= (let [[content old-name new-name] x]
                  (replace-old-page! content old-name new-name))
                y)
       ["#foo bla [[foo]] bla #foo" "foo" "bar"]
       "#bar bla [[bar]] bla #bar"

       ["#logseq/foo bla [[logseq/foo]] bla [[file:./pages/logseq.foo.org][logseq/foo]] bla #logseq/foo" "logseq/foo" "logseq/bar"]
       "#logseq/bar bla [[logseq/bar]] bla [[file:./pages/logseq.bar.org][logseq/bar]] bla #logseq/bar"))

(deftest test-unlink-page-ref
  (are [x y] (= (let [[content page-name] x]
                  (page-handler/unlink-page-ref content page-name))
                y)
    ["bla [[foo]] bla" "foo"] "bla foo bla"
    ["bla [[Foo Bar]] bla" "foo bar"] "bla Foo Bar bla"
    ["bla [[C++]] and [[foo (bar)]]" "c++"] "bla C++ and [[foo (bar)]]"
    ["bla [[C++]] and [[foo (bar)]]" "foo (bar)"] "bla [[C++]] and foo (bar)"
    ["bla [[logseq/foo]] bla" "logseq/foo"] "bla logseq/foo bla"
    ["bla [[foobar]] bla" "foo"] "bla [[foobar]] bla"
    ["bla [[file:./foo.org][foo]] bla" "foo"] "bla foo bla"
    ["bla [[file:./pages/logseq.foo.org][custom label]] bla [[logseq/foo]]" "logseq/foo"]
    "bla custom label bla logseq/foo"
    ["See [[file:./other.org][Other]] and [[file:./foo.org][Foo]]" "foo"]
    "See [[file:./other.org][Other]] and Foo"
    ["See [[file:./pages/myfoo.org][myfoo]]" "foo"]
    "See [[file:./pages/myfoo.org][myfoo]]"
    ["cost [[$100]] and [[a^b]] and [[foo\\]]" "$100"] "cost $100 and [[a^b]] and [[foo\\]]"
    ["cost [[$100]] and [[a^b]] and [[foo\\]]" "a^b"] "cost [[$100]] and a^b and [[foo\\]]"
    ["cost [[$100]] and [[a^b]] and [[foo\\]]" "foo\\"] "cost [[$100]] and [[a^b]] and foo\\"
    ["See [my label]([[Old Note]]) here" "Old Note"] "See my label here"
    ["See [Old Note]([[Old Note]]) here" "old note"] "See Old Note here"
    ["{{embed [[Old Note]]}}" "Old Note"] ""
    ["before {{embed [[Old Note]]}} after" "Old Note"] "before after"
    ["See [Old Note](file:./pages/Old Note.md) here" "Old Note"] "See Old Note here"
    ["See [Custom](file:../pages/logseq.foo.md) here" "logseq/foo"] "See Custom here"
    ["See [myfoo](file:./pages/myfoo.md) here" "foo"] "See [myfoo](file:./pages/myfoo.md) here"))

(deftest test-remove-tag-ref
  (are [x y] (= (let [[content page-name] x]
                  (page-handler/remove-tag-ref content page-name))
                y)
    ["#[[foo bar]]" "foo bar"] ""
    ["hello #[[foo bar]] world" "foo bar"] "hello world"
    ["hello #[[foo bar]]" "foo bar"] "hello"
    ["#[[foo bar]] world" "foo bar"] "world"
    ["#[[Foo Bar]]" "foo bar"] ""
    ["hello #[[C++]] world" "c++"] "hello world"
    ["#foo" "foo"] ""
    ["hello #foo world" "foo"] "hello world"
    ["#foo #foobar bar#foo" "foo"] "#foobar bar#foo"
    ["line1 #[[foo]]\nline2" "foo"] "line1\nline2"
    ["line1 #[[foo]]\r\nline2\r\n" "foo"] "line1\r\nline2\r\n"
    ["hello #foo\r\nworld" "foo"] "hello\r\nworld"
    ["两份健康 #中文 看来" "中文"] "两份健康 看来"
    ["两份健康 #[[旧笔记]] 看来" "旧笔记"] "两份健康 看来"
    ["see #Old Note here" "Old Note"] "see #Old Note here"
    ["(#[[OldNote]])" "OldNote"] "()"
    ["（#[[旧笔记]]）" "旧笔记"] "（）"
    ["hello #[[$100]] world" "$100"] "hello world"))

(deftest test-remove-tags-property-ref
  (are [x y] (= (let [[content page-name format] x]
                  (page-handler/remove-tags-property-ref content page-name format))
                y)
    ["tags:: [[旧笔记]]" "旧笔记" :markdown] ""
    ["tags:: [[旧笔记]]\r\n" "旧笔记" :markdown] ""
    ["title:: A\r\ntags:: [[旧笔记]]\r\nauthor:: B" "旧笔记" :markdown] "title:: A\r\nauthor:: B"
    ["tags:: [[A]], [[旧笔记]], [[B]]\r\n" "旧笔记" :markdown] "tags:: [[A]], [[B]]\r\n"
    ["title:: A\ntags:: [[旧笔记]]\nauthor:: B" "旧笔记" :markdown] "title:: A\nauthor:: B"
    ["tags:: [[A]], [[旧笔记]], [[B]]" "旧笔记" :markdown] "tags:: [[A]], [[B]]"
    ["tags:: [[旧笔记]], [[B]]" "旧笔记" :markdown] "tags:: [[B]]"
    ["tags:: [[A]], [[旧笔记]]" "旧笔记" :markdown] "tags:: [[A]]"
    ["tags:: 旧笔记, 其他" "旧笔记" :markdown] "tags:: 其他"
    ["tags:: #[[旧笔记]], #其他" "旧笔记" :markdown] "tags:: #其他"
    ["tags:: [[My Tag]], [[Other]]" "my tag" :markdown] "tags:: [[Other]]"
    ["tags:: [[Smith, John]], [[Other]]" "Smith, John" :markdown] "tags:: [[Other]]"
    ["tags:: [[Old Note]] [[Keep]]" "Old Note" :markdown] "tags:: [[Keep]]"
    [":PROPERTIES:\n:tags: [[旧笔记]]\n:END:" "旧笔记" :org] ""
    [":PROPERTIES:\n:title: A\n:tags: [[旧笔记]], [[B]]\n:END:" "旧笔记" :org]
    ":PROPERTIES:\n:title: A\n:tags: [[B]]\n:END:"
    ["#+tags: [[旧笔记]]" "旧笔记" :org] ""
    ["#+tags: [[旧笔记]], [[B]]" "旧笔记" :org] "#+tags: [[B]]"))

(deftest test-remove-page-refs-from-content
  (are [x y] (= (let [[content page-name format] x]
                  (page-handler/remove-page-refs-from-content content page-name format))
                y)
    ["tags:: [[旧笔记]], [[保留]]\nsee [[旧笔记]] and #[[旧笔记]] end" "旧笔记" :markdown]
    "tags:: [[保留]]\nsee 旧笔记 and end"

    ["related:: [[旧笔记]]\n#旧笔记 text" "旧笔记" :markdown]
    "related:: 旧笔记\ntext"

    ["(#[[OldNote]]) （#[[OldNote]]）" "OldNote" :markdown]
    "() （）"

    ["tags:: [[Old Note]]\r\nsee [lbl]([[Old Note]]) and {{embed [[Old Note]]}}\r\n" "Old Note" :markdown]
    "see lbl and\r\n"))

(deftest test-remove-page-ref-from-properties
  (are [x y] (= (let [[props page-name format] x]
                  (page-handler/remove-page-ref-from-properties props page-name format))
                y)
    [{:tags #{"旧笔记" "其他"}} "旧笔记" :markdown] {:tags #{"其他"}}
    [{:tags #{"旧笔记"}} "旧笔记" :markdown] {}
    [{:tags ["旧笔记"]} "旧笔记" :markdown] {}
    [{:tags "旧笔记"} "旧笔记" :markdown] {}
    [{:related "see [[旧笔记]] #[[旧笔记]]"} "旧笔记" :markdown] {:related "see 旧笔记"}))

(deftest test-delete-removes-backlink-refs
  (testing "delete! with :remove-refs? true cleans up refs in other pages and syncs them"
    (let [synced-pages (atom [])]
      (load-test-files [{:file/path "pages/Old Note.md"
                         :file/content "- self ref [[Old Note]]"}
                        {:file/path "pages/Other.md"
                         :file/content "tags:: [[Old Note]], [[Keep]]\n- see [[Old Note]] here\n- note #[[Old Note]] end\n- block\n  related:: see [[Old Note]]"}
                        {:file/path "pages/Stub.md"
                         :file/content "tags:: [[Old Note]]"}])
      (let [other-page-id (:db/id (db/entity [:block/name "other"]))
            stub-page-id (:db/id (db/entity [:block/name "stub"]))
            old-page-id (:db/id (db/entity [:block/name "old note"]))]
        (with-redefs [outliner-file/sync-to-file (fn
                                                   ([page-ref]
                                                    (swap! synced-pages conj [(:db/id page-ref) nil]))
                                                   ([page-ref op]
                                                    (swap! synced-pages conj [(:db/id page-ref) op])))
                      route-handler/redirect-to-home! (fn [] nil)
                      ui-handler/re-render-root! (fn [] nil)]
          (page-handler/delete! "Old Note" #() :delete-file? false :remove-refs? true))
        (is (nil? (db/entity [:block/name "old note"])))
        (is (= #{[other-page-id nil] [stub-page-id :delete-blocks]} (set @synced-pages)))
        (is (empty? (db/get-page-blocks-no-cache "stub")))
        (let [other-page (db/entity [:block/name "other"])
              blocks (db/get-page-blocks-no-cache "other")
              contents (set (map :block/content blocks))
              pre-block (first (filter :block/pre-block? blocks))
              related-block (first (filter #(contains? (:block/properties %) :related) blocks))]
          (is (contains? contents "see Old Note here"))
          (is (contains? contents "note end"))
          (is (= #{"Keep"} (set (:tags (:block/properties pre-block)))))
          (is (= #{"Keep"} (set (:tags (:block/properties other-page)))))
          (is (= "[[Keep]]" (:tags (:block/properties-text-values pre-block))))
          (is (= "see Old Note" (:related (:block/properties-text-values related-block))))
          (is (not-any? (fn [b]
                          (or (some #(= old-page-id (:db/id %)) (:block/refs b))
                              (some #(= old-page-id (:db/id %)) (:block/path-refs b))))
                        blocks)))))))

(deftest test-delete-keeps-refs-when-remove-refs-false
  (testing "delete! with default :remove-refs? false leaves other pages untouched"
    (let [synced-pages (atom [])]
      (load-test-files [{:file/path "pages/Old Note.md"
                         :file/content "- content"}
                        {:file/path "pages/Other.md"
                         :file/content "- see [[Old Note]] here"}])
      (with-redefs [outliner-file/sync-to-file (fn
                                                 ([page-ref]
                                                  (swap! synced-pages conj (:db/id page-ref)))
                                                 ([page-ref _]
                                                  (swap! synced-pages conj (:db/id page-ref))))
                    route-handler/redirect-to-home! (fn [] nil)
                    ui-handler/re-render-root! (fn [] nil)]
        (page-handler/delete! "Old Note" #() :delete-file? false))
      (is (empty? @synced-pages))
      (let [blocks (db/get-page-blocks-no-cache "other")]
        (is (some #(= "see [[Old Note]] here" (:block/content %)) blocks))))))

(deftest test-rename-updates-property-refs-and-text-values
  (testing "rename! updates :block/properties-text-values and page properties for referencing blocks"
    (let [synced-pages (atom [])]
      (load-test-files [{:file/path "pages/RTX Spark.md"
                         :file/content "- content"}
                        {:file/path "pages/Notes.md"
                         :file/content (str "author:: Alice\n"
                                            "see-also:: [[RTX Spark]]\n"
                                            "- block one\n"
                                            "  see-also:: [[RTX Spark]]\n"
                                            "- block two\n"
                                            "  see-also:: [[RTX Spark]], [[Other]]\n"
                                            "- block three\n"
                                            "  see-also:: [[rtx spark]]")}])
      (let [notes-page-id (:db/id (db/entity [:block/name "notes"]))]
        (with-redefs [outliner-file/sync-to-file (fn [page-ref]
                                                   (swap! synced-pages conj (:db/id page-ref)))
                      page-handler/rename-file! (fn [_ _ cb] (when cb (cb)))
                      ui-handler/re-render-root! (fn [] nil)]
          (page-handler/rename-page-aux "RTX Spark" "NVIDIA RTX Spark" false))
        (is (contains? (set @synced-pages) notes-page-id))
        (let [notes-page (db/entity [:block/name "notes"])
              blocks (db/get-page-blocks-no-cache "notes")
              pre-block (first (filter :block/pre-block? blocks))
              block-one (first (filter #(string/starts-with? (:block/content %) "block one") blocks))
              block-two (first (filter #(string/starts-with? (:block/content %) "block two") blocks))
              block-three (first (filter #(string/starts-with? (:block/content %) "block three") blocks))]
          (testing "pre-block (page properties) content, properties, text-values, and order"
            (is (string/includes? (:block/content pre-block) "see-also:: [[NVIDIA RTX Spark]]"))
            (is (= #{"NVIDIA RTX Spark"} (:see-also (:block/properties pre-block))))
            (is (= "[[NVIDIA RTX Spark]]" (:see-also (:block/properties-text-values pre-block))))
            (is (= [:author :see-also] (vec (:block/properties-order pre-block)))))
          (testing "owning page entity properties and properties-text-values"
            (is (= #{"NVIDIA RTX Spark"} (:see-also (:block/properties notes-page))))
            (is (= "[[NVIDIA RTX Spark]]" (:see-also (:block/properties-text-values notes-page)))))
          (testing "regular block property"
            (is (string/includes? (:block/content block-one) "see-also:: [[NVIDIA RTX Spark]]"))
            (is (= #{"NVIDIA RTX Spark"} (:see-also (:block/properties block-one))))
            (is (= "[[NVIDIA RTX Spark]]" (:see-also (:block/properties-text-values block-one)))))
          (testing "multi-value block property"
            (is (= #{"NVIDIA RTX Spark" "Other"} (:see-also (:block/properties block-two))))
            (is (= "[[NVIDIA RTX Spark]], [[Other]]" (:see-also (:block/properties-text-values block-two)))))
          (testing "case-insensitive page ref in property"
            (is (string/includes? (:block/content block-three) "see-also:: [[NVIDIA RTX Spark]]"))
            (is (= #{"NVIDIA RTX Spark"} (:see-also (:block/properties block-three))))
            (is (= "[[NVIDIA RTX Spark]]" (:see-also (:block/properties-text-values block-three))))))))))

(deftest test-rename-property-page-updates-keys-and-order
  (testing "renaming a property page updates property keys in properties, properties-text-values, properties-order, and page entity"
    (load-test-files [{:file/path "pages/see-also.md"
                       :file/content "- prop page"}
                      {:file/path "pages/Notes.md"
                       :file/content "author:: Alice\nsee-also:: [[RTX Spark]]\n- item\n  see-also:: [[RTX Spark]]"}])
    (with-redefs [outliner-file/sync-to-file (fn [_] nil)
                  page-handler/rename-file! (fn [_ _ cb] (when cb (cb)))
                  ui-handler/re-render-root! (fn [] nil)]
      (page-handler/rename-page-aux "see-also" "related-to" false))
    (let [notes-page (db/entity [:block/name "notes"])
          blocks (db/get-page-blocks-no-cache "notes")
          pre-block (first (filter :block/pre-block? blocks))
          item-block (first (filter #(string/starts-with? (:block/content %) "item") blocks))]
      (is (string/includes? (:block/content pre-block) "related-to:: [[RTX Spark]]"))
      (is (= #{"RTX Spark"} (:related-to (:block/properties pre-block))))
      (is (= "[[RTX Spark]]" (:related-to (:block/properties-text-values pre-block))))
      (is (= [:author :related-to] (vec (:block/properties-order pre-block))))
      (is (= #{"RTX Spark"} (:related-to (:block/properties notes-page))))
      (is (= "[[RTX Spark]]" (:related-to (:block/properties-text-values notes-page))))
      (is (= "[[RTX Spark]]" (:related-to (:block/properties-text-values item-block)))))))

#_(cljs.test/test-ns 'frontend.handler.page-test)
