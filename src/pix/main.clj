(ns pix.main
  "Sobe a API com Jetty. Porta pela variável PORT (padrão 8070)."
  (:require [pix.api :as api]
            [ring.adapter.jetty :as jetty])
  (:gen-class))

(defn -main [& _]
  (let [port (parse-long (or (System/getenv "PORT") "8070"))]
    (println (str "pix-brcode ouvindo em http://0.0.0.0:" port))
    (jetty/run-jetty #'api/app {:port port :host "0.0.0.0" :join? true})))
