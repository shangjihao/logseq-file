(ns frontend.format.callout-test
  (:require [cljs.test :refer [deftest is testing are]]
            [clojure.string :as string]
            [frontend.format.callout :as callout]
            [frontend.format.mldoc :as mldoc]
            [logseq.graph-parser.mldoc :as gp-mldoc]))

(defn- parse-md-quote
  "Parse a markdown string via mldoc and return the inner blocks of the first Quote AST node."
  [md]
  (let [ast (mldoc/->edn md (gp-mldoc/default-config :markdown))
        quote-node (some (fn [[node _pos]]
                           (when (= "Quote" (first node)) node))
                         ast)]
    (second quote-node)))

(deftest test-normalize-callout-type
  (testing "existing Logseq 6 types stay unchanged (case-insensitive)"
    (are [raw expected] (= expected (callout/normalize-callout-type raw))
      "note"      "note"
      "NOTE"      "note"
      "tip"       "tip"
      "hint"      "tip"
      "important" "important"
      "caution"   "caution"
      "warning"   "warning"
      "attention" "warning"
      "pinned"    "pinned"))
  (testing "Obsidian 10 types and official aliases normalize to their own canonical types"
    (are [raw expected] (= expected (callout/normalize-callout-type raw))
      "abstract" "abstract"
      "summary"  "abstract"
      "tldr"     "abstract"
      "info"     "info"
      "todo"     "todo"
      "success"  "success"
      "check"    "success"
      "done"     "success"
      "question" "question"
      "help"     "question"
      "faq"      "question"
      "failure"  "failure"
      "fail"     "failure"
      "missing"  "failure"
      "danger"   "danger"
      "error"    "danger"
      "bug"      "bug"
      "example"  "example"
      "quote"    "quote"
      "cite"     "quote"))
  (testing "unknown types fall back to note"
    (is (= "note" (callout/normalize-callout-type "custom-thing")))
    (is (= "note" (callout/normalize-callout-type "")))))

(deftest test-parse-callout-basic-and-custom-title
  (testing "basic callout with no custom title"
    (let [res (callout/parse-callout (parse-md-quote "> [!note]\n> 正文内容"))]
      (is (= "note" (:raw-type res)))
      (is (= "note" (:admonition-type res)))
      (is (nil? (:foldable res)))
      (is (nil? (:title-inlines res)))
      (is (seq (:body-blocks res)))))

  (testing "custom title with inline markdown"
    (let [res (callout/parse-callout (parse-md-quote "> [!note] 关于 **Agent Loop** 的思考\n> Agent Loop 本质上是一个反馈循环。"))]
      (is (= "note" (:admonition-type res)))
      (is (nil? (:foldable res)))
      (is (seq (:title-inlines res)))
      (is (some #(= "Emphasis" (first %)) (:title-inlines res)))
      (is (seq (:body-blocks res)))))

  (testing "foldable collapsed (-) and expanded (+)"
    (let [collapsed (callout/parse-callout (parse-md-quote "> [!tip]- 点击展开详情\n> 默认折叠内容"))
          expanded  (callout/parse-callout (parse-md-quote "> [!tip]+ 实现原理\n> 默认展开内容"))
          no-title  (callout/parse-callout (parse-md-quote "> [!info]-\n> 仅折叠无标题"))]
      (is (= :collapsed (:foldable collapsed)))
      (is (= "tip" (:admonition-type collapsed)))
      (is (seq (:title-inlines collapsed)))
      (is (= :expanded (:foldable expanded)))
      (is (= :collapsed (:foldable no-title)))
      (is (= "info" (:admonition-type no-title)))
      (is (nil? (:title-inlines no-title))))))

(deftest test-parse-callout-edge-cases
  (testing "single-line callout with title and no body"
    (let [res (callout/parse-callout (parse-md-quote "> [!warning] 仅标题"))]
      (is (= "warning" (:admonition-type res)))
      (is (seq (:title-inlines res)))
      (is (= [] (:body-blocks res)))))

  (testing "multi-paragraph and multi-block callout preserves all body content without leading break"
    (let [res (callout/parse-callout (parse-md-quote "> [!abstract] 摘要\n>\n> 第一段\n>\n> 第二段"))
          body-str (pr-str (:body-blocks res))
          first-body-inlines (second (first (:body-blocks res)))
          multi-block-res (callout/parse-callout
                           [["Paragraph" [["Plain" "[!todo] 待办"]]]
                            ["Paragraph_Sep" 1]
                            ["Paragraph" [["Plain" "块 1"]]]
                            ["Paragraph" [["Plain" "块 2"]]]])]
      (is (= "abstract" (:admonition-type res)))
      (is (not= "Break_Line" (ffirst first-body-inlines)))
      (is (string/includes? body-str "第一段"))
      (is (string/includes? body-str "第二段"))
      (is (= "todo" (:admonition-type multi-block-res)))
      (is (= 2 (count (:body-blocks multi-block-res))))))

  (testing "nested callout preserves inner Quote block"
    (let [res (callout/parse-callout (parse-md-quote "> [!note] 外层\n> > [!tip] 内层\n> > 内层内容"))
          inner-quote (some #(when (= "Quote" (first %)) %) (:body-blocks res))]
      (is (= "note" (:admonition-type res)))
      (is (some? inner-quote))
      (is (= "tip" (:admonition-type (callout/parse-callout (second inner-quote)))))))

  (testing "non-callout blockquotes return nil"
    (is (nil? (callout/parse-callout (parse-md-quote "> 普通引用文本"))))
    (is (nil? (callout/parse-callout (parse-md-quote "> [note] 缺少感叹号"))))
    (is (nil? (callout/parse-callout (parse-md-quote "> [!note]紧贴文字无空格"))))
    (is (nil? (callout/parse-callout [])))))

(deftest test-callout-title-interactive-target
  (testing "interactive targets inside foldable title are detected"
    (let [link-target #js {:closest (fn [sel] (when (string/includes? sel "a") #js {}))}
          plain-target #js {:closest (fn [_] nil)}]
      (is (true? (callout/interactive-title-target? link-target)))
      (is (false? (callout/interactive-title-target? plain-target)))
      (is (false? (callout/interactive-title-target? nil))))))

(deftest test-markdown-callout-command-template
  (testing "callout command types include existing 6 admonitions plus new Obsidian callouts, excluding org-only blocks"
    (are [t expected] (= expected (callout/callout-command-type? t))
      "note"      true
      "NOTE"      true
      "tip"       true
      "important" true
      "caution"   true
      "pinned"    true
      "warning"   true
      "abstract"  true
      "info"      true
      "todo"      true
      "success"   true
      "question"  true
      "failure"   true
      "danger"    true
      "bug"       true
      "quote"     true
      "example"   true
      "query"     false
      "src"       false
      "export"    false
      "center"    false
      "comment"   false))
  (testing "markdown callout template formats > [!type] with cursor on body line"
    (is (= {:template "> [!note]\n> " :backward-pos 0}
           (callout/markdown-callout-template "note" nil)))
    (is (= {:template "> [!tip]\n> " :backward-pos 0}
           (callout/markdown-callout-template "TIP" nil)))
    (is (= {:template "> [!quote]\n> " :backward-pos 0}
           (callout/markdown-callout-template "quote" nil)))
    (is (= {:template "> [!example]\n> " :backward-pos 0}
           (callout/markdown-callout-template "example" nil)))
    (is (= {:template "> [!warning] 注意\n> " :backward-pos 0}
           (callout/markdown-callout-template "warning" "注意")))))
