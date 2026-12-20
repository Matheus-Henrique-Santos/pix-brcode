(ns pix.api
  "API HTTP: gerar, ler e desenhar BR Codes Pix."
  (:require [clojure.string :as str]
            [malli.core :as mc]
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
            [reitit.ring.middleware.muuntaja :as muuntaja]
            [reitit.swagger-ui :as swagger-ui])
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
  [:map {:closed true
         :json-schema/example {:type "static" :key "52998224725" :name "Joao da Silva"
                               :city "Recife" :amountCents 1050 :txid "PEDIDO42"}}
   [:type {:description "static: chave Pix no código; dynamic: URL da cobrança do PSP (uso único)"}
    [:enum "static" "dynamic"]]
   [:name {:description "Nome do recebedor (sem acento no código; cortado em 25 caracteres)"}
    [:string {:min 1 :max 200}]]
   [:city {:description "Cidade do recebedor (cortada em 15 caracteres)"} [:string {:min 1 :max 200}]]
   [:key {:optional true :description "Só no estático: CPF, CNPJ, e-mail, +55 telefone ou EVP"}
    [:string {:max 100}]]
   [:url {:optional true :description "Só no dinâmico: URL HTTPS da cobrança (até 77 caracteres sem https://)"}
    [:string {:max 200}]]
   [:amountCents {:optional true :description "Valor em centavos (1050 = R$ 10,50)"} [:int {:min 1}]]
   [:txid {:optional true :description "Só no estático: 1 a 25 letras ou dígitos (padrão ***)"}
    [:string {:max 25}]]
   [:description {:optional true :description "Texto exibido ao pagador (só no estático)"}
    [:string {:max 99}]]])

(def CreateResponse
  [:map
   [:payload :string]
   [:warnings {:optional true
               :description "Só aparece quando algo foi ajustado (ex.: nome acima de 25 ou cidade acima de 15 caracteres, cortados)"}
    [:vector [:map [:field :string] [:code :string] [:value :string] [:message :string]]]]])

(def ParseRequest
  [:map {:closed true
         :json-schema/example {:payload (str "00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-426655440000"
                                             "5204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***63041D3D")}}
   [:payload {:description "Texto copia e cola do BR Code"} [:string {:max 512}]]])

(def ParseResponse
  [:map
   [:type {:description "static: chave Pix; dynamic: URL da cobrança; recurrence: só autoriza o Pix Automático, sem pagamento agora"}
    [:enum "static" "dynamic" "recurrence"]]
   [:key {:optional true} :string]
   [:keyType {:optional true} [:enum "cpf" "cnpj" "email" "phone" "evp"]]
   [:url {:optional true} :string]
   [:recurrenceUrl {:optional true :description "URL da recorrência do Pix Automático, com ou sem pagamento junto"} :string]
   [:amountCents {:optional true :description "No dinâmico é só informativo: vale o valor da cobrança na URL"} :int]
   [:name :string]
   [:city :string]
   [:txid {:optional true} :string]
   [:description {:optional true} :string]
   [:withdrawalFacilitator {:optional true
                            :description "Pix Saque: ISPB de quem entrega o dinheiro (26.03). Com ele, não é uma compra"}
    :string]
   [:reusable :boolean]])

(def QrRequest
  [:map {:closed true}
   [:payload {:description "BR Code válido (é conferido antes de desenhar)"} [:string {:max 512}]]
   [:size {:optional true :description "Lado da imagem em pixels"} [:int {:min qr/min-size :max qr/max-size}]]])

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
              :txid "txid só vale para BR Code estático (no dinâmico o txid fica na cobrança do PSP)"
              :description "description só vale para BR Code estático (no dinâmico o texto fica na cobrança do PSP)"}})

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
       :body (let [avisos (brcode/warnings data)]
               (cond-> {:payload (if (= "dynamic" (:type body))
                                   (brcode/dynamic-code data)
                                   (brcode/static-code data))}
                 (seq avisos) (assoc :warnings (mapv #(-> %
                                                          (update :field name)
                                                          (update :code name))
                                                     avisos))))}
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
      (let [{:keys [key-type amount-cents recurrence-url withdrawal-facilitator reusable?] :as data} (reader/parse payload)]
        {:status 200
         :body (cond-> (-> data
                           (dissoc :key-type :amount-cents :recurrence-url :withdrawal-facilitator :reusable?)
                           (update :type name)
                           (assoc :reusable reusable?))
                 key-type       (assoc :keyType (name key-type))
                 recurrence-url (assoc :recurrenceUrl recurrence-url)
                 withdrawal-facilitator (assoc :withdrawalFacilitator withdrawal-facilitator)
                 amount-cents   (assoc :amountCents amount-cents))})))

(defn- qr-code [{{{:keys [payload size]} :body} :parameters}]
  (or (invalid-code-response payload)
      {:status 200
       :headers {"Content-Type" "image/png"}
       :body (ByteArrayInputStream. (qr/png (str/trim payload) (or size qr/default-size)))}))

;; ---------------------------------------------------------------- app

(defn- limits-message
  "Mensagem de limite: tamanho do texto ou faixa do número."
  [schema value]
  (let [{:keys [min max]} (mc/properties schema)
        texto? (string? value)
        n (if texto? (count value) value)]
    (cond
      (and min (< n min)) (if texto? (str "deve ter no mínimo " min " caractere(s)") (str "deve ser no mínimo " min))
      (and max (> n max)) (if texto? (str "deve ter no máximo " max " caracteres") (str "deve ser no máximo " max))
      :else "valor inválido")))

(def ^:private pt-br-errors
  "Mensagens dos erros de schema em português (as padrão do malli são em inglês)."
  (merge me/default-errors
         {::mc/missing-key {:error/message "campo obrigatório"}
          ::mc/extra-key {:error/message "campo não permitido"}
          ::mc/invalid-type {:error/message "tipo inválido"}
          :map {:error/message "deve ser um objeto JSON"}
          :enum {:error/fn (fn [{:keys [schema]} _]
                             (str "deve ser um de: " (str/join ", " (mc/children schema))))}
          :string {:error/fn (fn [{:keys [schema value]} _]
                               (if (string? value) (limits-message schema value) "deve ser texto"))}
          :int {:error/fn (fn [{:keys [schema value]} _]
                            (if (int? value) (limits-message schema value) "deve ser um número inteiro"))}}))

(defn- request-coercion-error [e _request]
  (let [{:keys [errors value]} (ex-data e)
        humanized (try (me/humanize {:value value :errors errors} {:errors pt-br-errors})
                       (catch Exception _ "valor inválido"))]
    {:status 400
     :body {:code "invalid_request"
            :problems (if (map? humanized)
                        (vec (for [[k msgs] humanized]
                               {:field (if (keyword? k) (subs (str k) 1) (str k)) :code "invalid_value"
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
  {400 {:description "Corpo inválido (invalid_request: campo desconhecido, tipo errado, JSON malformado)" :body ErrorBody}
   413 {:description "Corpo acima de 8 KB (payload_too_large)" :body ErrorBody}
   422 {:description "Dados recusados pelas regras do BR Code (invalid_field ao gerar, invalid_code ao ler)" :body ErrorBody}
   500 {:description "Erro inesperado (internal_error)" :body ErrorBody}})

(def ^:private json-only
  "Só JSON, o formato documentado. O padrão do Muuntaja também aceitaria EDN e Transit."
  (m/create (update m/default-options :formats select-keys ["application/json"])))

(def routes
  [["/openapi.json"
    {:get {:no-doc true
           :openapi {:openapi "3.1.0"
                     :info {:title "pix-brcode"
                            :version "1.0.0"
                            :description (str "Gera, lê e desenha BR Codes Pix (padrão EMV do Banco Central). "
                                              "Erros: {code, problems: [{field, code, message}]}; "
                                              "404 not_found e 405 method_not_allowed fora das rotas. "
                                              "Swagger UI em /docs.")}}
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
             :responses (merge {200 {:description "Imagem PNG do QR Code"}} error-responses)
             :openapi {:responses {200 {:content {"image/png" {:schema {:type "string" :format "binary"}}}}}}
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
             :muuntaja json-only
             :middleware [openapi/openapi-feature
                          muuntaja/format-negotiate-middleware
                          muuntaja/format-response-middleware
                          exception-middleware
                          muuntaja/format-request-middleware
                          coercion/coerce-request-middleware]}})
    (ring/routes
     (swagger-ui/create-swagger-ui-handler {:path "/docs" :url "/openapi.json"})
     (ring/create-default-handler
      {:not-found (constantly (plain-error 404 "not_found"))
       :method-not-allowed (constantly (plain-error 405 "method_not_allowed"))})))))
