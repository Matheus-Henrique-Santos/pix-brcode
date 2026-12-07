(ns pix.keys
  "Chaves Pix: classificação e validação dos cinco tipos aceitos pelo DICT
  (CPF, CNPJ, e-mail, telefone e chave aleatória/EVP)."
  (:require [clojure.string :as str]
            [pix.text :as text]))

(defn- digit-values
  "Valor de cada caractere no cálculo do dígito verificador. Para o CNPJ
  alfanumérico (Receita Federal, 2026) letras valem `código ASCII - 48`;
  para dígitos isso é o próprio dígito."
  [s]
  (mapv #(- (int %) 48) s))

(defn- weighted-sum [values weights]
  (reduce + (map * values weights)))

(defn cpf-valid?
  "CPF com 11 dígitos (sem pontuação) e dígitos verificadores corretos."
  [s]
  (boolean
   (and (re-matches #"\d{11}" s)
        (not (apply = s))
        (let [d   (digit-values s)
              dv  (fn [n] (let [r (mod (* 10 (weighted-sum (take n d)
                                                           (range (inc n) 1 -1)))
                                       11)]
                            (if (= r 10) 0 r)))]
          (and (= (dv 9) (d 9))
               (= (dv 10) (d 10)))))))

(defn cnpj-valid?
  "CNPJ com 14 posições (12 alfanuméricas maiúsculas + 2 dígitos
  verificadores), sem pontuação."
  [s]
  (boolean
   (and (re-matches #"[0-9A-Z]{12}\d{2}" s)
        (not (apply = s))
        (let [d  (digit-values s)
              w1 [5 4 3 2 9 8 7 6 5 4 3 2]
              w2 [6 5 4 3 2 9 8 7 6 5 4 3 2]
              dv (fn [ws] (let [r (mod (weighted-sum d ws) 11)]
                            (if (< r 2) 0 (- 11 r))))]
          (and (= (dv w1) (d 12))
               (= (dv w2) (d 13)))))))

(def ^:private evp-re
  #"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

(def ^:private email-re
  #"[\x21-\x7E&&[^@]]+@[\x21-\x7E&&[^@]]+\.[\x21-\x7E&&[^@]]+")

(def max-length
  "Tamanho máximo de uma chave Pix (e-mail)."
  77)

(defn parse
  "Classifica e normaliza uma chave Pix.

  Devolve `{:type t :value v}` com `t` em #{:cpf :cnpj :email :phone :evp}
  e `v` no formato canônico (CPF/CNPJ sem pontuação, e-mail e EVP em
  minúsculas, telefone +55DDNNNNNNNNN), ou `nil` se a chave for inválida."
  [key]
  (when (string? key)
    (let [k (str/trim key)]
      (cond
        (str/includes? k "@")
        (let [v (text/lower k)]
          (when (and (<= (count v) max-length) (re-matches email-re v))
            {:type :email :value v}))

        (str/starts-with? k "+")
        (let [v (str/replace k #"[\s()\-]" "")]
          (when (re-matches #"\+55[1-9]{2}9?\d{8}" v)
            {:type :phone :value v}))

        (re-matches evp-re (text/lower k))
        {:type :evp :value (text/lower k)}

        :else
        (let [v (text/upper (str/replace k #"[.\-/\s]" ""))]
          (cond
            (cpf-valid? v)  {:type :cpf :value v}
            (cnpj-valid? v) {:type :cnpj :value v}))))))
