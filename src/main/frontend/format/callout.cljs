(ns frontend.format.callout
  "Parsing and template helpers for Obsidian-style Markdown callouts."
  (:require [clojure.string :as string]))

(def ^:private alias->type
  {"note"      "note"
   "tip"       "tip"
   "hint"      "tip"
   "important" "important"
   "caution"   "caution"
   "warning"   "warning"
   "attention" "warning"
   "pinned"    "pinned"
   "abstract"  "abstract"
   "summary"   "abstract"
   "tldr"      "abstract"
   "info"      "info"
   "todo"      "todo"
   "success"   "success"
   "check"     "success"
   "done"      "success"
   "question"  "question"
   "help"      "question"
   "faq"       "question"
   "failure"   "failure"
   "fail"      "failure"
   "missing"   "failure"
   "danger"    "danger"
   "error"     "danger"
   "bug"       "bug"
   "example"   "example"
   "quote"     "quote"
   "cite"      "quote"})

(def ^:private callout-header-re
  #"^[ \t]*\[!([a-zA-Z0-9_-]+)\]([+-])?(?:([ \t]+)(.*))?$")

(defn normalize-callout-type
  "Normalize a raw callout type (or Obsidian alias) to its canonical admonition type.
  Unknown types fall back to \"note\"."
  [raw-type]
  (get alias->type (some-> raw-type string/lower-case) "note"))

(defn- break-line?
  [node]
  (and (vector? node)
       (contains? #{"Break_Line" "Hard_Break_Line"} (first node))))

(defn- text-node?
  [node]
  (and (vector? node)
       (contains? #{"Plain" "Spaces"} (first node))
       (string? (second node))))

(defn- split-first-line
  "Split an inline AST sequence into [first-line-inlines rest-inlines] at the first line break."
  [inlines]
  (loop [acc []
         remaining inlines]
    (if-let [node (first remaining)]
      (cond
        (break-line? node)
        [acc (vec (rest remaining))]

        (and (text-node? node) (string/includes? (second node) "\n"))
        (let [[head tail] (string/split (second node) #"\r?\n" 2)
              next-acc (if (seq head) (conj acc [(first node) head]) acc)
              next-rest (cond-> (vec (rest remaining))
                          (seq tail) (->> (into [[(first node) tail]])))]
          [next-acc next-rest])

        :else
        (recur (conj acc node) (rest remaining)))
      [acc []])))

(defn- blank-inlines?
  [inlines]
  (every? (fn [node]
            (and (text-node? node)
                 (string/blank? (second node))))
          inlines))

(defn parse-callout
  "Parse the inner block AST sequence of a [\"Quote\" l] node as an Obsidian callout.
  Returns nil if the quote does not start with a valid [!type] callout marker."
  [quote-blocks]
  (when (seq quote-blocks)
    (let [first-block (first quote-blocks)]
      (when (and (vector? first-block)
                 (= "Paragraph" (first first-block)))
        (let [[first-line rest-inlines] (split-first-line (second first-block))
              leading-text-nodes (take-while text-node? first-line)
              after-leading (vec (drop (count leading-text-nodes) first-line))
              leading-text (apply str (map second leading-text-nodes))]
          (when-let [[_ raw-type fold-str ws rest-text] (re-matches callout-header-re leading-text)]
            (when (or (some? ws) (empty? after-leading))
              (let [raw-title-inlines (cond-> []
                                        (and (some? rest-text) (pos? (count rest-text)))
                                        (conj ["Plain" rest-text])
                                        (seq after-leading)
                                        (into after-leading))
                    title-inlines (when (and (seq raw-title-inlines)
                                             (not (blank-inlines? raw-title-inlines)))
                                    raw-title-inlines)
                    remaining-blocks (rest quote-blocks)
                    trimmed-rest-inlines (vec (drop-while break-line? rest-inlines))
                    body-blocks (if (and (seq trimmed-rest-inlines)
                                         (not (blank-inlines? trimmed-rest-inlines)))
                                  (into [["Paragraph" trimmed-rest-inlines]] remaining-blocks)
                                  (vec (drop-while #(and (vector? %)
                                                         (= "Paragraph_Sep" (first %)))
                                                   remaining-blocks)))]
                {:raw-type        raw-type
                 :admonition-type (normalize-callout-type raw-type)
                 :foldable        (case fold-str
                                    "-" :collapsed
                                    "+" :expanded
                                    nil)
                 :title-inlines   title-inlines
                 :body-blocks     body-blocks}))))))))

(defn interactive-title-target?
  "Returns true if the DOM event target is inside an interactive element (link, block ref, input, button)
  that should handle its own click instead of toggling callout fold state."
  [target]
  (boolean (and target
                (fn? (.-closest target))
                (.closest target "a, .block-ref-wrap, input, button"))))

(def ^:private callout-command-types
  #{"note" "tip" "important" "caution" "pinned" "warning"
    "abstract" "info" "todo" "success" "question" "failure" "danger" "bug"
    "example" "quote"})

(defn callout-command-type?
  "Returns true if the `<` block command type should expand to Markdown callout syntax."
  [type]
  (contains? callout-command-types (some-> type string/lower-case)))

(defn markdown-callout-template
  "Build the editor insertion template and cursor backward-pos for a Markdown callout `<` command."
  [type optional]
  (let [t (string/lower-case (name type))
        header (str "> [!" t "]" (when (seq optional) (str " " optional)))]
    {:template (str header "\n> ")
     :backward-pos 0}))
