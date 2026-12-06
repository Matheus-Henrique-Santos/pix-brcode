(ns pix.tlv
  "Codificação TLV (id-tamanho-valor) do padrão EMV usado pelo BR Code Pix.

  Cada campo é `II` (id, 2 dígitos) + `TT` (tamanho do valor, 2 dígitos) +
  valor (1 a 99 caracteres ASCII imprimíveis). Alguns ids são templates cujo
  valor é, ele mesmo, uma sequência de campos TLV (ex.: 26 – conta Pix,
  62 – dados adicionais).

  Erros são `ex-info` com `:pix/error` no ex-data, para o chamador poder
  traduzir cada caso numa mensagem por campo."
  (:require [clojure.string :as str]))

(def max-value-length
  "Maior valor que cabe num campo (o tamanho tem só 2 dígitos)."
  99)

(defn- error
  [type message data]
  (ex-info message (assoc data :pix/error type)))

(defn- two-digits? [s]
  (boolean (and (string? s) (re-matches #"\d{2}" s))))

(defn- printable-ascii? [s]
  (every? #(<= 32 (int %) 126) s))

(defn normalize-id
  "Aceita id como inteiro (0–99) ou string de 2 dígitos e devolve a string."
  [id]
  (cond
    (and (int? id) (<= 0 id 99)) (format "%02d" id)
    (two-digits? id)             id
    :else (throw (error :invalid-id
                        (str "Id de campo inválido: " (pr-str id)
                             " (esperado 00–99)")
                        {:id id}))))

(defn template-id?
  "Ids cujo valor é uma lista de subcampos TLV: 26–51 (contas de arranjos
  de pagamento, 26 = Pix), 62 (dados adicionais) e 80–99 (templates livres)."
  [id]
  (let [n (parse-long (normalize-id id))]
    (or (<= 26 n 51) (= 62 n) (<= 80 n 99))))

(defn field
  "Codifica um único campo TLV.

  (field 0 \"01\") ;=> \"000201\""
  [id value]
  (let [id (normalize-id id)]
    (when-not (string? value)
      (throw (error :invalid-value
                    (str "Valor do campo " id " deve ser texto")
                    {:id id :value value})))
    (let [n (count value)]
      (when-not (<= 1 n max-value-length)
        (throw (error :invalid-length
                      (str "Campo " id " tem " n " caracteres (permitido 1–"
                           max-value-length ")")
                      {:id id :length n})))
      (when-not (printable-ascii? value)
        (throw (error :invalid-charset
                      (str "Campo " id " contém caracteres fora do ASCII imprimível")
                      {:id id :value value})))
      (str id (format "%02d" n) value))))

(defn encode
  "Codifica uma sequência de pares `[id valor]`, na ordem dada.

  O valor pode ser texto ou, para templates, outra sequência de pares, que é
  codificada recursivamente:

  (encode [[0 \"01\"] [26 [[0 \"br.gov.bcb.pix\"] [1 \"chave\"]]]])"
  [fields]
  (str/join
   (for [[id value] fields]
     (field id (if (string? value) value (encode value))))))

(defn decode
  "Lê uma string TLV e devolve um vetor `[{:id \"00\" :value \"01\"} ...]`
  na ordem em que os campos aparecem. Não interpreta templates (ver
  `decode-tree`).

  Lança ex-info com `:pix/error` = `:truncated`, `:invalid-id` ou
  `:invalid-length`, e `:position` com o índice do campo problemático."
  [^String s]
  (when-not (string? s)
    (throw (error :invalid-value "Payload deve ser texto" {:value s})))
  (let [total (count s)]
    (loop [pos 0
           acc []]
      (if (= pos total)
        acc
        (do
          (when (< (- total pos) 4)
            (throw (error :truncated
                          (str "Payload truncado na posição " pos)
                          {:position pos})))
          (let [id     (subs s pos (+ pos 2))
                len-tx (subs s (+ pos 2) (+ pos 4))]
            (when-not (two-digits? id)
              (throw (error :invalid-id
                            (str "Id inválido " (pr-str id) " na posição " pos)
                            {:position pos :id id})))
            (when-not (two-digits? len-tx)
              (throw (error :invalid-length
                            (str "Tamanho inválido " (pr-str len-tx)
                                 " no campo " id)
                            {:position pos :id id})))
            (let [len   (parse-long len-tx)
                  start (+ pos 4)
                  end   (+ start len)]
              (when (zero? len)
                (throw (error :invalid-length
                              (str "Campo " id " com tamanho 00")
                              {:position pos :id id})))
              (when (> end total)
                (throw (error :truncated
                              (str "Campo " id " declara " len
                                   " caracteres, mas o payload termina antes")
                              {:position pos :id id :length len})))
              (recur end (conj acc {:id id :value (subs s start end)})))))))))

(defn decode-tree
  "Como `decode`, mas templates (ver `template-id?`) têm o valor decodificado
  em subcampos. Erros dentro de um template trazem `:pix/field` com o id do
  template."
  [s]
  (mapv (fn [{:keys [id value] :as f}]
          (if (template-id? id)
            (try
              (assoc f :value (decode value))
              (catch clojure.lang.ExceptionInfo e
                (throw (ex-info (str "Template " id ": " (ex-message e))
                                (assoc (ex-data e) :pix/field id)
                                e))))
            f))
        (decode s)))
