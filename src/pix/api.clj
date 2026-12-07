(ns pix.api
  "API HTTP: gerar, ler e desenhar BR Codes Pix."
  (:require [clojure.string :as str]
            [malli.error :as me]
            [muuntaja.core :as m]
            [pix.brcode :as brcode]
            [pix.qr :as qr]
            [pix.reader :as reader]
            [reitit.coercion.malli :as rcm]
            [reitit.openapi :as openapi]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as coercion]
            [reitit.ring.middleware.exception :as exception]
            [reitit.ring.middleware.muuntaja :as muuntaja])
  (:import (java.io ByteArrayInputStream InputStream)))

;; ---------------------------------------------------------------- schemas

(def Problem
  [:map
   [:field :string]
   [:code :string]
   [:message :string]])

(def ErrorBody
  [:map
   [:code :string]
   [:problems [:vector Problem]]])

(def CreateRequest
  [:map {:closed true}
   [:type [:enum "static" "dynamic"]]
   [:name [:string {:min 1 :max 200}]]
   [:city [:string {:min 1 :max 200}]]
   [:key {:optional true} [:string {:max 100}]]
   [:url {:optional true} [:string {:max 200}]]
   [:amountCents {:optional true} [:int {:min 1}]]
   [:txid {:optional true} [:string {:max 25}]]
   [:description {:optional true} [:string {:max 99}]]])

(def CreateResponse
  [:map [:payload :string]])

(def ParseRequest
  [:map {:closed true} [:payload [:string {:max 512}]]])

(def ParseResponse
  [:map
   [:type [:enum "static" "dynamic"]]
   [:key {:optional true} :string]
   [:keyType {:optional true} [:enum "cpf" "cnpj" "email" "phone" "evp"]]
   [:url {:optional true} :string]
   [:amountCents {:optional true} :int]
   [:name :string]
   [:city :string]
   [:txid {:optional true} :string]
   [:description {:optional true} :string]
   [:reusable :boolean]])

(def QrRequest
  [:map {:closed true}
   [:payload [:string {:max 512}]]
   [:size {:optional true} [:int {:min qr/min-size :max qr/max-size}]]])

;; ---------------------------------------------------------------- helpers

(defn- camel-name
  "Nome de campo como no JSON da API: :merchant-account → \"merchantAccount\"."
  [k]
  (let [[head & tail] (str/split (name k) #"-")]
    (apply str head (map str/capitalize tail))))

(defn- code-name
  "Código de erro em snake_case: :crc-mismatch → \"crc_mismatch\"."
  [k]
  (str/replace (name k) "-" "_"))

(defn- api-problems [problems]
  (mapv (fn [{:keys [field code message]}]
          {:field (camel-name field) :code (code-name code) :message message})
        problems))

(defn- unprocessable [code problems]
  {:status 422 :body {:code code :problems (api-problems problems)}})

(defn- invalid-code-response [payload]
  (when-let [problems (seq (reader/problems payload))]
    (unprocessable "invalid_code" problems)))

;; ---------------------------------------------------------------- handlers

(def ^:private fields-by-type
  "Campos que só fazem sentido num dos tipos: no estático não há URL; no dinâmico a
  chave e o txid ficam na cobrança publicada pelo PSP (o payload leva txid ***)."
  {"static"  {:url "url só vale para BR Code dinâmico"}
   "dynamic" {:key  "key só vale para BR Code estático (o dinâmico aponta para a URL da cobrança)"
              :txid "txid só vale para BR Code estático (no dinâmico o txid fica na cobrança do PSP)"}})

(defn- misplaced-fields [body]
  (seq (for [[field message] (fields-by-type (:type body))
             :when (contains? body field)]
         {:field field :code :not-allowed-for-type :message message})))

(defn- create-code [body]
  (let [data {:key (:key body) :url (:url body) :name (:name body)
              :city (:city body) :amount-cents (:amountCents body)
              :txid (:txid body) :description (:description body)}]
    (try
      {:status 200
       :body {:payload (if (= "dynamic" (:type body))
                         (brcode/dynamic-code data)
                         (brcode/static-code data))}}
      (catch clojure.lang.ExceptionInfo e
        (let [{:pix/keys [error field]} (ex-data e)]
          (if error
            (unprocessable "invalid_field"
                           [{:field (or field :payload) :code :invalid-value
                             :message (ex-message e)}])
            (throw e)))))))

(defn- create [{{body :body} :parameters}]
  (if-let [problems (misplaced-fields body)]
    (unprocessable "invalid_field" problems)
    (create-code body)))

(defn- parse [{{{:keys [payload]} :body} :parameters}]
  (or (invalid-code-response payload)
      (let [{:keys [key-type amount-cents reusable?] :as data} (reader/parse payload)]
        {:status 200
         :body (cond-> (-> data
                           (dissoc :key-type :amount-cents :reusable?)
                           (update :type name)
                           (assoc :reusable reusable?))
                 key-type     (assoc :keyType (name key-type))
                 amount-cents (assoc :amountCents amount-cents))})))

(defn- qr-code [{{{:keys [payload size]} :body} :parameters}]
  (or (invalid-code-response payload)
      {:status 200
       :headers {"Content-Type" "image/png"}
       :body (ByteArrayInputStream. (qr/png (str/trim payload) (or size qr/default-size)))}))

;; ---------------------------------------------------------------- app

(defn- request-coercion-error [e _request]
  (let [{:keys [errors value]} (ex-data e)
        humanized (try (me/humanize {:value value :errors errors})
                       (catch Exception _ "valor inválido"))]
    {:status 400
     :body {:code "invalid_request"
            :problems (if (map? humanized)
                        (vec (for [[k msgs] humanized]
                               {:field (name k) :code "invalid_value"
                                :message (str/join "; " (flatten [msgs]))}))
                        [{:field "body" :code "invalid_value"
                          :message (str/join "; " (flatten [humanized]))}])}}))

(defn- malformed-body [_e _request]
  {:status 400
   :body {:code "invalid_request"
          :problems [{:field "body" :code "malformed_json"
                      :message "Corpo da requisição não é JSON válido"}]}})

(defn- internal-error [^Exception e _request]
  (binding [*out* *err*]
    (println "erro inesperado:" (.getMessage e))
    (.printStackTrace e))
  {:status 500
   :body {:code "internal_error"
          :problems [{:field "server" :code "internal_error"
                      :message "Erro inesperado"}]}})

(def exception-middleware
  (exception/create-exception-middleware
   (merge exception/default-handlers
          {:reitit.coercion/request-coercion request-coercion-error
           :muuntaja/decode malformed-body
           ::exception/default internal-error})))

(def ^:private coercion
  "Malli sem remover chaves extras: corpo com campo desconhecido é recusado
  (400), em vez de o campo ser ignorado em silêncio."
  (rcm/create (assoc rcm/default-options :strip-extra-keys false)))

(def ^:private error-responses
  {400 {:description "Corpo inválido" :body ErrorBody}
   422 {:description "Dados recusados pelas regras do BR Code" :body ErrorBody}})

(def routes
  [["/openapi.json"
    {:get {:no-doc true
           :openapi {:openapi "3.1.0"
                     :info {:title "pix-brcode"
                            :version "1.0.0"
                            :description "Gera, lê e desenha BR Codes Pix (padrão EMV do Banco Central)."}}
           :handler (openapi/create-openapi-handler)}}]
   ["/health"
    {:get {:no-doc true
           :handler (fn [_] {:status 200 :body {:status "UP"}})}}]
   ["/v1/brcode"
    {:tags #{"brcode"}}
    [""
     {:post {:summary "Gera o texto copia e cola de um BR Code estático ou dinâmico"
             :parameters {:body CreateRequest}
             :responses (merge {200 {:body CreateResponse}} error-responses)
             :handler create}}]
    ["/parse"
     {:post {:summary "Lê e valida um BR Code, apontando cada problema por campo"
             :parameters {:body ParseRequest}
             :responses (merge {200 {:body ParseResponse}} error-responses)
             :handler parse}}]
    ["/qr"
     {:post {:summary "Imagem PNG do QR Code de um BR Code válido"
             :parameters {:body QrRequest}
             :responses (merge {200 {:description "Imagem PNG (image/png)"}} error-responses)
             :handler qr-code}}]]])

(defn- plain-error
  "Resposta de erro fora das rotas (sem negociação de formato)."
  [status code]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"}
   :body (str "{\"code\":\"" code "\",\"problems\":[]}")})

(def max-body-bytes
  "Maior corpo aceito. O maior pedido válido (payload de 512 caracteres) cabe com folga."
  8192)

(def ^:private too-large
  {:status 413
   :headers {"Content-Type" "application/json; charset=utf-8"}
   :body (str "{\"code\":\"payload_too_large\",\"problems\":[{\"field\":\"body\","
              "\"code\":\"payload_too_large\",\"message\":\"Corpo da requisição passa de "
              max-body-bytes " bytes\"}]}")})

(defn wrap-body-limit
  "Recusa com 413 corpo acima de max-body-bytes: pelo Content-Length declarado ou, sem ele
  (chunked), lendo no máximo um byte além do limite. O handler recebe o corpo já em memória."
  [handler]
  (fn [request]
    (let [declared (some-> (get-in request [:headers "content-length"]) str/trim parse-long)
          body     (:body request)]
      (cond
        (and declared (> declared max-body-bytes)) too-large
        (instance? InputStream body)
        (let [bytes (.readNBytes ^InputStream body (inc max-body-bytes))]
          (if (> (alength bytes) max-body-bytes)
            too-large
            (handler (assoc request :body (ByteArrayInputStream. bytes)))))
        :else (handler request)))))

(def app
  (wrap-body-limit
   (ring/ring-handler
    (ring/router
     routes
     {:data {:coercion coercion
             :muuntaja m/instance
             :middleware [openapi/openapi-feature
                          muuntaja/format-negotiate-middleware
                          muuntaja/format-response-middleware
                          exception-middleware
                          muuntaja/format-request-middleware
                          coercion/coerce-request-middleware]}})
    (ring/create-default-handler
     {:not-found (constantly (plain-error 404 "not_found"))
      :method-not-allowed (constantly (plain-error 405 "method_not_allowed"))}))))
