(ns frontend.components.sticky-note
  (:require [frontend.context.i18n :refer [t]]
            [frontend.handler.editor :as editor-handler]
            [frontend.modules.outliner.file :as outliner-file]
            [frontend.state :as state]
            [frontend.sticky-note :as sticky-note]
            [frontend.ui :as ui]
            [frontend.util :as util]
            [rum.core :as rum]))

(defn- flush-sticky-note-edits!
  [repo page-name]
  (editor-handler/save-current-block! {})
  (outliner-file/flush-page! repo page-name))

(rum/defc sticky-note-header < rum/reactive
  []
  (let [pinned?    (state/sub :ui/sticky-note-always-on-top?)
        collapsed? (state/sub :ui/sticky-note-collapsed?)
        page-name  (state/sub :ui/sticky-note-page)
        repo       (state/sub :git/current-repo)
        flush-fn   #(flush-sticky-note-edits! repo page-name)]
    [:header#head.cp__header.cp__sticky-note-header.flex.flex-row.items-center.justify-between
     {:on-double-click (fn [^js e]
                         (let [target (.-target e)]
                           (when-not (and target (.closest target ".cp__sticky-note-actions"))
                             (sticky-note/toggle-collapsed!
                              collapsed?
                              state/set-sticky-note-collapsed!))))}
     [:div.cp__sticky-note-title.truncate.select-none
      {:title page-name}
      page-name]
     [:div.cp__sticky-note-actions.flex.flex-row.items-center
      [:button.button.icon.cp__sticky-note-btn
       {:title      (t :sticky-note/open-in-app)
        :aria-label (t :sticky-note/open-in-app)
        :on-click   #(sticky-note/open-in-app! repo page-name flush-fn)}
       (ui/icon "external-link" {:size 16})]
      [:button.button.icon.cp__sticky-note-btn
       {:class        (util/classnames [{:is-pinned pinned?}])
        :title        (t (if pinned? :sticky-note/unpin :sticky-note/pin))
        :aria-label   (t (if pinned? :sticky-note/unpin :sticky-note/pin))
        :aria-pressed (boolean pinned?)
        :on-click     #(sticky-note/toggle-always-on-top!
                        pinned?
                        state/set-sticky-note-always-on-top!)}
       (ui/icon (if pinned? "pinned" "pin") {:size 16})]
      [:button.button.icon.cp__sticky-note-btn.cp__sticky-note-close
       {:title      (t :sticky-note/close)
        :aria-label (t :sticky-note/close)
        :on-click   #(sticky-note/close-sticky-note! flush-fn)}
       (ui/icon "x" {:size 16})]]]))
