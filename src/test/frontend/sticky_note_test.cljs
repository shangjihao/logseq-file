(ns frontend.sticky-note-test
  (:require [cljs.test :refer [deftest is testing]]
            [frontend.state :as state]
            [frontend.sticky-note :as sticky-note]))

(deftest parse-sticky-note-params-test
  (testing "returns nil when sticky-note param is absent or false"
    (is (nil? (sticky-note/parse-sticky-note-params "")))
    (is (nil? (sticky-note/parse-sticky-note-params "?foo=bar")))
    (is (nil? (sticky-note/parse-sticky-note-params "?sticky-note=0&page=Test")))
    (is (nil? (sticky-note/parse-sticky-note-params "?sticky-note=1&repo=foo&page="))))
  (testing "parses standard and special-character page names and repos"
    (let [repo "logseq_local_/Users/me/My Graph"
          page "Project/A & B? #1 100% 笔记"
          search (str "?sticky-note=1&repo=" (js/encodeURIComponent repo)
                      "&page=" (js/encodeURIComponent page))]
      (is (= {:sticky-note? true :repo repo :page-name page}
             (sticky-note/parse-sticky-note-params search))))))

(deftest sticky-note-allowed-route-test
  (testing "allows only :page matching locked page name case-insensitively"
    (is (true? (sticky-note/sticky-note-allowed-route?
                "My Page" {:to :page :path-params {:name "my page"}})))
    (is (true? (sticky-note/sticky-note-allowed-route?
                "My Page" {:data {:name :page} :path-params {:name "MY PAGE"}})))
    (is (false? (sticky-note/sticky-note-allowed-route?
                 "My Page" {:to :page :path-params {:name "Other Page"}})))
    (is (false? (sticky-note/sticky-note-allowed-route?
                 "My Page" {:to :home})))
    (is (false? (sticky-note/sticky-note-allowed-route?
                 "My Page" {:data {:name :settings}})))))

(deftest shortcut-allowed-test
  (testing "blocks navigation and sidebar shortcuts only in sticky-note mode"
    (is (true? (sticky-note/shortcut-allowed? false :go/search)))
    (is (false? (sticky-note/shortcut-allowed? true :go/search)))
    (is (false? (sticky-note/shortcut-allowed? true :go/journals)))
    (is (false? (sticky-note/shortcut-allowed? true :ui/toggle-left-sidebar)))
    (is (false? (sticky-note/shortcut-allowed? true :ui/toggle-right-sidebar)))
    (is (true? (sticky-note/shortcut-allowed? true :editor/undo)))))

(deftest sticky-note-sidebar-guards-test
  (let [orig @state/state]
    (try
      (swap! state/state assoc
             :ui/sticky-note? true
             :ui/sidebar-open? false
             :ui/left-sidebar-open? false)
      (state/open-right-sidebar!)
      (state/toggle-sidebar-open?!)
      (state/set-left-sidebar-open! true)
      (is (false? (:ui/sidebar-open? @state/state)))
      (is (false? (:ui/left-sidebar-open? @state/state)))
      (finally
        (reset! state/state orig)))))
