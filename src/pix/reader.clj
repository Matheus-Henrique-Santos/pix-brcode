(ns pix.reader
  "Leitura e validação de BR Code Pix (o texto \"copia e cola\").

  `problems` lista tudo o que está errado de uma vez, campo a campo, para
  quem chama mostrar ao usuário; `parse` devolve os dados ou lança ex-info
  com a mesma lista."
  (:require [clojure.string :as str]
            [pix.crc16 :as crc]
            [pix.keys :as pix-keys]
            [pix.text :as text]
            [pix.tlv :as tlv]))

(def gui "br.gov.bcb.pix")

(defn- problem [field code message]
  {:field field :code code :message message})

(defn- value-of [fields id]
  (some #(when (= id (:id %)) (:value %)) fields))

(defn- crc-problems [s fields]
  (let [{:keys [id value]} (peek fields)]
    (cond
      (not= "63" id)
      [(problem :crc :crc-missing "O campo 63 (CRC) deve ser o último do payload")]

      (not (re-matches #"[0-9A-Fa-f]{4}" value))
      [(problem :crc :crc-invalid "O CRC deve ter 4 dígitos hexadecimais")]

      :else
      (let [expected (crc/crc16 (subs s 0 (- (count s) 4)))]
        (when-not (= expected (text/upper value))
          [(problem :crc :crc-mismatch
                    (str "CRC " value " não confere com o conteúdo (esperado "
                         expected ")"))])))))

(defn- pix-account
  "Primeiro template de conta (26–51) cujo GUI é o do Pix."
  [fields]
  (some (fn [{:keys [id value]}]
          (when (and (vector? value)
                     (<= 26 (parse-long id) 51)
                     (some-> (value-of value "00") text/lower (= gui)))
            value))
        fields))

(defn- amount-cents [s]
  (when-let [[_ int-part dec-part] (and (<= (count s) 13)
                                        (re-matches #"(\d+)(?:\.(\d{1,2}))?" s))]
    (+ (* 100 (parse-long int-part))
       (parse-long (subs (str (or dec-part "") "00") 0 2)))))

(defn- duplicates [fields]
  (for [[id n] (frequencies (map :id fields)) :when (> n 1)]
    (problem :payload :duplicate-field (str "Campo " id " aparece " n " vezes"))))

(defn- analyze
  "Devolve {:data mapa :problems vetor}."
  [raw]
  (let [s (str/trim (str raw))]
    (if (str/blank? s)
      {:problems [(problem :payload :empty "Payload vazio")]}
      (try
        (let [fields  (tlv/decode-tree s)
              top     #(value-of fields %)
              account (pix-account fields)
              poi     (top "01")
              pix-key (some-> account (value-of "01"))
              url     (some-> account (value-of "25"))
              parsed  (some-> pix-key pix-keys/parse)
              amount  (top "54")
              cents   (some-> amount amount-cents)
              txid    (some-> (top "62") (value-of "05"))
              checks  [(when-not (and (= "00" (:id (first fields))) (= "01" (top "00")))
                         (problem :payload-format :invalid-format
                                  "O payload deve começar com o campo 00 = 01"))
                       (when (and poi (not (#{"11" "12"} poi)))
                         (problem :point-of-initiation :invalid-value
                                  "Campo 01 deve ser 11 (reutilizável) ou 12 (uso único)"))
                       (when-not account
                         (problem :merchant-account :missing-pix-account
                                  "Nenhuma conta Pix (GUI br.gov.bcb.pix) nos campos 26–51"))
                       (when (and account (not pix-key) (not url))
                         (problem :merchant-account :missing-key-or-url
                                  "A conta Pix deve ter chave (01) ou URL (25)"))
                       (when (and pix-key (not url) (not parsed))
                         (problem :key :invalid-key (str "Chave Pix inválida: " pix-key)))
                       (when (and parsed (not url) (not= pix-key (:value parsed)))
                         (problem :key :non-canonical-key
                                  (str "Chave fora do formato do DICT (esperado "
                                       (:value parsed) ")")))
                       (when (and pix-key url)
                         (problem :merchant-account :key-and-url
                                  "A conta Pix não pode ter chave (01) e URL (25) ao mesmo tempo"))
                       (when (and url (or (> (count url) 77)
                                          (re-find #"^[A-Za-z][A-Za-z0-9+.\-]*://" url)))
                         (problem :url :invalid-value
                                  "URL (26.25) deve vir sem esquema e ter até 77 caracteres"))
                       (when (re-find #"[^\x20-\x7E]" s)
                         (problem :payload :invalid-charset
                                  "O payload só pode ter caracteres ASCII imprimíveis"))
                       (when (some-> (top "59") count (> 25))
                         (problem :name :too-long "Campo 59 (nome) tem mais de 25 caracteres"))
                       (when (some-> (top "60") count (> 15))
                         (problem :city :too-long "Campo 60 (cidade) tem mais de 15 caracteres"))
                       (when-not txid
                         (problem :txid :missing
                                  "Campo 62.05 (txid) é obrigatório; use *** quando não houver"))
                       (when (and txid (not= "***" txid) (not (re-matches #"[A-Za-z0-9]{1,25}" txid)))
                         (problem :txid :invalid-value
                                  "Campo 62.05 (txid) deve ser *** ou ter de 1 a 25 letras ou dígitos"))
                       (when-not (some->> (top "52") (re-matches #"\d{4}"))
                         (problem :mcc :invalid-value "Campo 52 (MCC) deve ter 4 dígitos"))
                       (when-not (= "986" (top "53"))
                         (problem :currency :invalid-value "Campo 53 (moeda) deve ser 986 (BRL)"))
                       (when (and amount (not (some-> cents pos?)))
                         (problem :amount :invalid-value
                                  (str "Valor inválido: " amount " (use ponto, ex.: 10.50)")))
                       (when-not (= "BR" (top "58"))
                         (problem :country :invalid-value "Campo 58 (país) deve ser BR"))
                       (when-not (top "59")
                         (problem :name :missing "Campo 59 (nome do recebedor) é obrigatório"))
                       (when-not (top "60")
                         (problem :city :missing "Campo 60 (cidade) é obrigatório"))]]
          {:data (into {}
                       (remove (comp nil? val))
                       {:type         (cond url :dynamic pix-key :static)
                        :key          (when-not url (:value parsed))
                        :key-type     (when-not url (:type parsed))
                        :url          url
                        :description  (some-> account (value-of "02"))
                        :amount-cents cents
                        :name         (top "59")
                        :city         (top "60")
                        :txid         txid
                        :reusable?    (not= "12" poi)})
           :problems (vec (concat (crc-problems s fields)
                                  (duplicates fields)
                                  (remove nil? checks)))})
        (catch clojure.lang.ExceptionInfo e
          (let [{:pix/keys [error field]} (ex-data e)]
            {:problems [(problem (if field (keyword (str "field-" field)) :payload)
                                 (or error :invalid-tlv)
                                 (ex-message e))]}))))))

(defn problems
  "Vetor de problemas `{:field :code :message}` do BR Code; vazio se válido."
  [s]
  (:problems (analyze s)))

(defn parse
  "Lê um BR Code válido e devolve seus dados:

  {:type :static, :key \"…\", :key-type :evp, :name \"…\", :city \"…\",
   :amount-cents 1050, :txid \"…\", :description \"…\", :reusable? true}

  (dinâmico traz :url no lugar de :key). Se houver problemas, lança ex-info
  com `:pix/error :invalid-code` e `:pix/problems`."
  [s]
  (let [{:keys [data problems]} (analyze s)]
    (if (seq problems)
      (throw (ex-info (str "BR Code inválido: " (:message (first problems)))
                      {:pix/error :invalid-code :pix/problems problems}))
      data)))
