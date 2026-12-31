(ns frontend.sticky-note-test
  (:require [cljs.test :refer [deftest is testing]]
            [electron.ipc :as ipc]
            [frontend.config :as config]
            [frontend.handler.plugin :as plugin-handler]
            [frontend.handler.ui :as ui-handler]
            [frontend.state :as state]
            [frontend.sticky-note :as sticky-note]
            [frontend.storage :as storage]
            [frontend.util :as util]
            [reitit.core :as r]))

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
      (is (= {:sticky-note? true :standby? false :repo repo :page-name page}
             (sticky-note/parse-sticky-note-params search)))))
  (testing "parses standby=1 for pre-warmed pool windows"
    (let [repo "logseq_local_/Users/me/My Graph"
          search (str "?sticky-note=1&standby=1&repo=" (js/encodeURIComponent repo))]
      (is (= {:sticky-note? true :standby? true :repo repo :page-name nil}
             (sticky-note/parse-sticky-note-params search))))))

(deftest parse-window-repo-param-test
  (testing "extracts repo param for non-sticky main windows"
    (is (nil? (sticky-note/parse-window-repo-param "")))
    (is (= "logseq_local_/Users/me/Graph B"
           (sticky-note/parse-window-repo-param
            (str "?repo=" (js/encodeURIComponent "logseq_local_/Users/me/Graph B")))))))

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
                 "My Page" {:data {:name :settings}}))))
  (testing "matches Reitit round-trip route for special-character page names"
    (let [router (r/router [["/page/:name" {:name :page}]] nil)]
      (doseq [page-name ["Project/A & B? #1 100% 笔记"
                         "Dec 29th, 2026"
                         "foo/bar"]]
        (let [match (r/match-by-name router :page {:name page-name})]
          (is (true? (sticky-note/sticky-note-allowed-route? page-name match))
              (str "Should allow matched route for " page-name)))))))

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

(deftest sticky-note-right-sidebar-persistence-guard-test
  (let [orig @state/state
        writes (atom [])]
    (try
      (swap! state/state assoc :ui/sticky-note? true :ui/sidebar-open? false)
      (with-redefs [storage/get (constantly {:open? true :blocks [["r" 1 :page]] :collapsed {}})
                    storage/set (fn [k v] (swap! writes conj [k v]))]
        (ui-handler/restore-right-sidebar-state!)
        (is (false? (:ui/sidebar-open? @state/state)))
        (ui-handler/persist-right-sidebar-state!)
        (is (empty? @writes)))
      (finally
        (reset! state/state orig)))))

(deftest close-sticky-note-flushes-before-ipc-test
  (let [events (atom [])]
    (with-redefs [util/electron? (constantly true)
                  ipc/ipc (fn [& args] (swap! events conj [:ipc args]))]
      (sticky-note/close-sticky-note! #(swap! events conj [:flush]))
      (is (= [[:flush] [:ipc ["window-close"]]] @events)))))

(deftest plugin-setup-skips-init-in-sticky-note-mode-test
  (let [orig @state/state
        events (atom [])]
    (try
      (swap! state/state assoc :ui/sticky-note? true)
      (with-redefs [config/lsp-enabled? true
                    plugin-handler/init-plugins! (fn [_] (swap! events conj :init-plugins))]
        (plugin-handler/setup! #(swap! events conj :callback))
        (is (= [:callback] @events)))
      (finally
        (reset! state/state orig)))))

(deftest plugin-hooks-skip-lsplugin-core-in-sticky-note-mode-test
  (let [orig @state/state]
    (try
      (swap! state/state assoc :ui/sticky-note? true)
      (with-redefs [config/lsp-enabled? true]
        ;; js/LSPluginCore is undefined in Node; both must safely no-op without ReferenceError
        (is (false? (plugin-handler/host-mounted!)))
        (is (nil? (plugin-handler/hook-plugin :app :theme-mode-changed {:mode "light"} nil))))
      (finally
        (reset! state/state orig)))))

(deftest sticky-note-disables-tooltip-test
  (let [orig @state/state]
    (try
      (swap! state/state assoc :ui/sticky-note? true)
      (is (false? (state/enable-tooltip?)))
      (finally
        (reset! state/state orig)))))
