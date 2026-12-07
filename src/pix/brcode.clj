(ns pix.brcode
  "Geração de BR Code Pix estático e dinâmico (manual do BR Code, Bacen).

  As funções recebem um mapa de dados e devolvem o texto \"copia e cola\"
  completo, já com o CRC no campo 63. Dados inválidos geram ex-info com
  `:pix/error :invalid-field` e `:pix/field` com a chave do mapa de entrada."
  (:require [clojure.string :as str]
            [pix.crc16 :as crc]
            [pix.keys :as pix-keys]
            [pix.text :as text]
            [pix.tlv :as tlv]))

(def gui "br.gov.bcb.pix")

(def ^:private limits
  {:name 25 :city 15 :txid 25 :url 77 :amount 13})

(defn- invalid [field message]
  (throw (ex-info message {:pix/error :invalid-field :pix/field field})))

(defn- required-text
  "Texto livre normalizado e truncado ao limite do campo."
  [field value]
  (let [v (when (string? value) (text/ascii value))]
    (when (str/blank? v)
      (invalid field (str (name field) " é obrigatório")))
    (text/truncate v (limits field))))

(defn format-amount
  "Centavos (inteiro > 0) no formato do campo 54: \"1234.50\"."
  [cents]
  (when-not (and (int? cents) (pos? cents))
    (invalid :amount-cents "Valor deve ser um inteiro positivo em centavos"))
  (let [s (format "%d.%02d" (quot cents 100) (rem cents 100))]
    (when (> (count s) (limits :amount))
      (invalid :amount-cents "Valor acima do máximo do BR Code"))
    s))

(defn- txid [value]
  (cond
    (nil? value) "***"
    (and (string? value) (re-matches #"[A-Za-z0-9]{1,25}" value)) value
    :else (invalid :txid "txid deve ter de 1 a 25 letras ou dígitos")))

(defn- url [value]
  (let [v (some-> value str str/trim (str/replace #"(?i)^https://" ""))]
    (when (or (str/blank? v)
              (not (re-matches #"[\x21-\x7E]+" v))
              (re-find #"^[A-Za-z][A-Za-z0-9+.\-]*://" v)
              (> (count v) (limits :url)))
      (invalid :url "URL do payload deve ser HTTPS, só com caracteres ASCII sem espaços e ter até 77 caracteres"))
    v))

(defn- account-template [field subfields]
  (let [encoded (try (tlv/encode subfields)
                     (catch clojure.lang.ExceptionInfo e
                       (invalid field (ex-message e))))]
    (when (> (count encoded) tlv/max-value-length)
      (invalid field "Chave e descrição somadas excedem o campo 26 (99 caracteres)"))
    subfields))

(defn- with-crc [fields]
  (let [payload (str (tlv/encode fields) "6304")]
    (str payload (crc/crc16 payload))))

;; ---------------------------------------------------------------------------
;; Avisos (não impedem a geração)

(def ^:private field-labels {:name "Nome do recebedor cortado" :city "Cidade cortada"})

(defn warnings
  "Campos de texto que foram cortados ao limite do BR Code; o app do pagador
  mostra a versão cortada. Vetor vazio quando nada mudou de tamanho.

  (warnings {:name \"Oficina Mecânica Torque e Filhos\" :city \"Recife\"})
  ;=> [{:field :name :code :truncated :value \"Oficina Mecanica Torque e\" ...}]"
  [data]
  (vec (for [field [:name :city]
             :let [v (get data field)]
             :when (string? v)
             :let [[t cut?] (text/fit v (limits field))]
             :when cut?]
         {:field field :code :truncated :value t
          :message (str (field-labels field) " em " (limits field) " caracteres: \"" t "\"")})))

(defn- merchant [{:keys [name city amount-cents]}]
  (let [amount (some-> amount-cents format-amount)]
    {:head [[52 "0000"] [53 "986"]]
     :amount (when amount [[54 amount]])
     :tail [[58 "BR"]
            [59 (required-text :name name)]
            [60 (required-text :city city)]]}))

(defn static-code
  "BR Code estático: chave Pix, valor opcional, txid opcional (padrão
  \"***\") e descrição opcional exibida ao pagador.

  (static-code {:key \"123e4567-e12b-12d1-a456-426655440000\"
                :name \"Fulano de Tal\" :city \"BRASILIA\"})"
  [{:keys [key description] :as data}]
  (let [parsed (or (pix-keys/parse key)
                   (invalid :key "Chave Pix inválida (CPF, CNPJ, e-mail, +55 telefone ou EVP)"))
        desc   (some-> description text/ascii not-empty)
        acct   (account-template :description
                                 (cond-> [[0 gui] [1 (:value parsed)]]
                                   desc (conj [2 desc])))
        {:keys [head amount tail]} (merchant data)]
    (with-crc (concat [[0 "01"] [26 acct]]
                      head amount tail
                      [[62 [[5 (txid (:txid data))]]]]))))

(defn dynamic-code
  "BR Code dinâmico: aponta para a URL (sem https://) onde o PSP recebedor
  publica a cobrança (payload JWS). Campo 01 = 12 (uso único)."
  [data]
  (let [{:keys [head amount tail]} (merchant data)]
    (with-crc (concat [[0 "01"] [1 "12"]
                       [26 (account-template :url [[0 gui] [25 (url (:url data))]])]]
                      head amount tail
                      [[62 [[5 "***"]]]]))))
