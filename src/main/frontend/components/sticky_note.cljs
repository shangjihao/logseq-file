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

(defn- start-header-drag!
  [^js e]
  (when (and (= 0 (.-button e))
             (not (some-> (.-target e) (.closest ".cp__sticky-note-actions"))))
    (let [start-screen-x (.-screenX e)
          start-screen-y (.-screenY e)
          start-win-x    js/window.screenX
          start-win-y    js/window.screenY
          raf-id         (atom nil)
          pending-pos    (atom nil)
          on-move        (fn [^js ev]
                           (let [dx (- (.-screenX ev) start-screen-x)
                                 dy (- (.-screenY ev) start-screen-y)]
                             (when (or (not= dx 0) (not= dy 0))
                               (reset! pending-pos [(+ start-win-x dx) (+ start-win-y dy)])
                               (when-not @raf-id
                                 (reset! raf-id
                                         (js/requestAnimationFrame
                                          (fn []
                                            (reset! raf-id nil)
                                            (when-let [[x y] @pending-pos]
                                              (reset! pending-pos nil)
                                              (sticky-note/set-position! x y)))))))))
          on-up          (fn cleanup []
                           (js/window.removeEventListener "mousemove" on-move)
                           (js/window.removeEventListener "mouseup" cleanup)
                           (when-let [id @raf-id]
                             (js/cancelAnimationFrame id)
                             (reset! raf-id nil)))]
      (js/window.addEventListener "mousemove" on-move)
      (js/window.addEventListener "mouseup" on-up))))

(rum/defc sticky-note-header < rum/reactive
  []
  (let [pinned?    (state/sub :ui/sticky-note-always-on-top?)
        collapsed? (state/sub :ui/sticky-note-collapsed?)
        page-name  (state/sub :ui/sticky-note-page)
        repo       (state/sub :git/current-repo)
        flush-fn   #(flush-sticky-note-edits! repo page-name)]
    [:header#head.cp__header.cp__sticky-note-header.flex.flex-row.items-center.justify-between
     {:on-mouse-down   start-header-drag!
      :on-double-click (fn [^js e]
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
        :title        (if pinned? (t :sticky-note/unpin) (t :sticky-note/pin))
        :aria-label   (if pinned? (t :sticky-note/unpin) (t :sticky-note/pin))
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
