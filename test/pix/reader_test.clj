(ns pix.reader-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [pix.brcode :as brcode]
            [pix.crc16 :as crc]
            [pix.keys :as pix-keys]
            [pix.reader :as reader]
            [pix.text :as text]
            [pix.tlv :as tlv]))

(def manual-example
  (str "00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-426655440000"
       "5204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***63041D3D"))

(defn- with-crc [fields]
  (let [p (str (tlv/encode fields) "6304")]
    (str p (crc/crc16 p))))

(defn- codes [s] (set (map :code (reader/problems s))))
(defn- fields [s] (set (map :field (reader/problems s))))

(deftest reads-the-manual-example
  (is (= {:type :static
          :key "123e4567-e12b-12d1-a456-426655440000"
          :key-type :evp
          :name "Fulano de Tal"
          :city "BRASILIA"
          :txid "***"
          :reusable? true}
         (reader/parse manual-example)))
  (testing "espaços e quebra de linha nas pontas são ignorados"
    (is (= :static (:type (reader/parse (str "  " manual-example "\n")))))))

(deftest reads-static-with-amount-and-description
  (is (= {:type :static :key "52998224725" :key-type :cpf
          :description "Cafe da manha" :amount-cents 123450
          :name "Joao da Silva" :city "Sao Paulo" :txid "PEDIDO42" :reusable? true}
         (reader/parse (brcode/static-code {:key "529.982.247-25" :name "João da Silva"
                                            :city "São Paulo" :amount-cents 123450
                                            :txid "PEDIDO42" :description "Café da manhã"})))))

(deftest reads-dynamic
  (is (= {:type :dynamic :url "pix.exemplo.com.br/qr/v2/9d36b84f"
          :amount-cents 1000 :name "Loja Exemplo" :city "Curitiba"
          :txid "***" :reusable? false}
         (reader/parse (brcode/dynamic-code {:url "https://pix.exemplo.com.br/qr/v2/9d36b84f"
                                             :name "Loja Exemplo" :city "Curitiba"
                                             :amount-cents 1000})))))

(def recurrence-example
  "Pix Automático só com a autorização: manual 2.10.0, seção 2.8.5.1."
  (str "00020126180014br.gov.bcb.pix5204000053039865802BR5913Fulano de Tal6008BRASILIA"
       "62070503***80740014br.gov.bcb.pix2552pix.example.com/rec/"
       "2353c790eefb11eaadc10242ac1200026304F2DA"))

(deftest reads-pix-automatico
  (let [url "pix.example.com/rec/2353c790eefb11eaadc10242ac120002"
        base [[0 "01"] [26 [[0 "br.gov.bcb.pix"] [1 "52998224725"]]]
              [52 "0000"] [53 "986"] [58 "BR"] [59 "Fulano"] [60 "Recife"] [62 [[5 "***"]]]]
        template (fn [u] [80 [[0 "br.gov.bcb.pix"] [25 u]]])]
    (testing "só a autorização, com o exemplo do manual"
      (is (= {:type :recurrence :recurrence-url url :name "Fulano de Tal" :city "BRASILIA"
              :txid "***" :reusable? true}
             (reader/parse recurrence-example))))
    (testing "junto com um pagamento"
      (is (= {:type :static :key "52998224725" :recurrence-url url}
             (select-keys (reader/parse (with-crc (conj base (template url))))
                          [:type :key :recurrence-url]))))
    (testing "template livre de outro arranjo não é recorrência"
      (is (nil? (:recurrence-url (reader/parse (with-crc (conj base [80 [[0 "br.com.outro"] [25 "x"]]])))))))
    (is (= #{:recurrence-url} (fields (with-crc (conj base (template "https://a.co"))))))
    (is (= #{:missing-key-or-url}
           (codes (with-crc (assoc base 1 [26 [[0 "br.gov.bcb.pix"]]])))))))

(deftest dynamic-ignores-amount-and-txid
  (let [code (with-crc [[0 "01"] [1 "12"] [26 [[0 "br.gov.bcb.pix"] [25 "psp.com/qr/1"]]]
                        [52 "0000"] [53 "986"] [54 "0.00"] [58 "BR"] [59 "Loja"] [60 "Natal"]
                        [62 [[5 "AB-CD"]]]])]
    (is (= [] (reader/problems code)))
    (is (nil? (:amount-cents (reader/parse code))))))

(deftest crc-problems
  (is (= #{:crc-mismatch} (codes (str/replace manual-example #"1D3D$" "1D3E"))))
  (is (str/includes? (:message (first (reader/problems (str/replace manual-example #"1D3D$" "0000"))))
                     "esperado 1D3D"))
  (is (= #{:crc-missing} (codes (str/replace manual-example #"63041D3D$" ""))))
  (is (= #{:crc-missing}
         (codes (str (str/replace manual-example #"63041D3D$" "") "63041D3D" "610801310100")))))

(deftest field-problems
  (let [base [[0 "01"] [26 [[0 "br.gov.bcb.pix"] [1 "52998224725"]]]
              [52 "0000"] [53 "986"] [58 "BR"] [59 "Fulano"] [60 "Recife"]
              [62 [[5 "***"]]]]]
    (is (empty? (reader/problems (with-crc base))))
    (testing "GUI sem diferenciar maiúsculas"
      (is (empty? (reader/problems (with-crc (assoc-in base [1 1 0 1] "BR.GOV.BCB.PIX"))))))
    (testing "conta Pix em outro template (27)"
      (is (= :static (:type (reader/parse (with-crc (assoc-in base [1 0] 27)))))))
    (is (= #{:merchant-account} (fields (with-crc (assoc-in base [1 1 0 1] "br.com.outro")))))
    (is (= #{:key} (fields (with-crc (assoc-in base [1 1 1 1] "52998224724")))))
    (is (= #{:currency :country}
           (fields (with-crc (-> base (assoc-in [3 1] "840") (assoc-in [4 1] "US"))))))
    (is (= #{:amount} (fields (with-crc (conj base [54 "10,00"])))))
    (is (= #{:amount} (fields (with-crc (conj base [54 "0.00"])))))
    (is (= 1050 (:amount-cents (reader/parse (with-crc (conj base [54 "10.5"]))))))
    (is (= #{:name :city} (fields (with-crc (vec (remove #(#{59 60} (first %)) base))))))
    (testing "limites do manual e formato canônico (revisão)"
      (is (= #{:txid} (fields (with-crc (pop base)))))
      (is (= #{:name} (fields (with-crc (assoc-in base [5 1] (apply str (repeat 26 "a")))))))
      (is (= #{:city} (fields (with-crc (assoc-in base [6 1] "Sao Jose dos Campos")))))
      (is (= #{:non-canonical-key} (codes (with-crc (assoc-in base [1 1 1 1] "529.982.247-25")))))
      (is (= #{:non-canonical-key} (codes (with-crc (assoc-in base [1 1 1 1] "Fulano@Exemplo.com")))))
      (is (= #{:key-and-url} (codes (with-crc (update-in base [1 1] conj [25 "psp.com/qr/1"])))))
      (is (= #{:url} (fields (with-crc (assoc-in base [1 1 1] [25 "https://psp.com/qr/1"])))))
      (is (contains? (codes (str/replace (with-crc base) "Fulano" "Fulanö")) :invalid-charset)))
    (is (= #{:point-of-initiation} (fields (with-crc (into [[0 "01"] [1 "13"]] (rest base))))))
    (is (= #{:payload-format} (fields (with-crc (assoc-in base [0 1] "02")))))
    (is (= #{:duplicate-field} (codes (with-crc (conj base [60 "Olinda"])))))))

(deftest ambiguous-destination
  (let [conta  (fn [id & subs] [id (into [[0 "br.gov.bcb.pix"]] subs)])
        codigo (fn [& contas]
                 (with-crc (concat [[0 "01"]] contas
                                   [[52 "0000"] [53 "986"] [58 "BR"] [59 "Fulano"] [60 "Recife"] [62 [[5 "***"]]]])))]
    (testing "duas chaves, duas URLs ou duas contas Pix: cada app pagaria uma"
      (is (= [{:field :field-26 :code :duplicate-field}]
             (mapv #(select-keys % [:field :code])
                   (reader/problems (codigo (conta 26 [1 "52998224725"] [1 "11222333000181"]))))))
      (is (= #{:duplicate-field} (codes (codigo (conta 26 [25 "psp.com/qr/1"] [25 "evil.com/qr/1"])))))
      (is (= #{:merchant-account}
             (fields (codigo (conta 26 [1 "52998224725"]) (conta 27 [1 "11222333000181"]))))))
    (testing "a recorrência segue a mesma regra"
      (is (= #{:recurrence-url}
             (fields (codigo (conta 26 [1 "52998224725"]) (conta 80 [25 "a.com/rec/1"]) (conta 81 [25 "b.com/rec/1"]))))))
    (testing "conta de outro arranjo ao lado da conta Pix continua valendo"
      (is (= "52998224725"
             (:key (reader/parse (codigo (conta 26 [1 "52998224725"])
                                         [27 [[0 "br.com.outro"] [1 "1"] [1 "2"]]]))))))))

(deftest pix-saque
  (let [com-fss (fn [fss] (with-crc [[0 "01"] [26 [[0 "br.gov.bcb.pix"] [1 "52998224725"] [3 fss]]]
                                     [52 "0000"] [53 "986"] [58 "BR"] [59 "Fulano"] [60 "Recife"] [62 [[5 "***"]]]]))]
    (is (= "12345678" (:withdrawal-facilitator (reader/parse (com-fss "12345678")))))
    (is (= #{:withdrawal-facilitator} (fields (com-fss "123"))))
    (is (not (contains? (reader/parse manual-example) :withdrawal-facilitator)))))

(deftest malformed
  (is (= #{:empty} (codes "   ")))
  (is (= #{:truncated} (codes "000201260")))
  (is (= #{:field-26} (fields "2605ab123")))
  (let [data (try (reader/parse "000201")
                  (catch clojure.lang.ExceptionInfo e (ex-data e)))]
    (is (= :invalid-code (:pix/error data)))
    (is (seq (:pix/problems data)))))

(def gen-alnum (gen/not-empty gen/string-alphanumeric))

(defspec parse-returns-what-static-code-was-given 200
  (prop/for-all [data (gen/hash-map :key (gen/fmap str gen/uuid)
                                    :name (gen/not-empty gen/string-ascii)
                                    :city gen-alnum
                                    :amount-cents (gen/choose 1 1000000000)
                                    :txid (gen/fmap #(subs % 0 (min 25 (count %))) gen-alnum))]
    (if (str/blank? (text/ascii (:name data)))
      true ; nome só com espaços/controle é recusado na geração
      (= {:type :static
          :key (:key data)
          :key-type :evp
          :name (text/truncate (text/ascii (:name data)) 25)
          :city (text/truncate (:city data) 15)
          :amount-cents (:amount-cents data)
          :txid (:txid data)
          :reusable? true}
         (reader/parse (brcode/static-code data))))))

(defn- seal
  "Fecha um payload em texto com o campo 63 e o CRC certo."
  [s]
  (let [body (str s "6304")]
    (str body (crc/crc16 body))))

(deftest txid-format
  (let [base (subs manual-example 0 (- (count manual-example) 8))
        trocar #(seal (str/replace base "62070503***" %))]
    (is (= [] (reader/problems (trocar "62070503ABC"))))
    (is (= [{:field :txid :code :invalid-value}]
           (mapv #(select-keys % [:field :code]) (reader/problems (trocar "62090505AB-CD")))))
    (is (= [:invalid-value]
           (mapv :code (reader/problems (trocar (str "6230" "0526" (apply str (repeat 26 "A"))))))))))

(defspec reader-never-throws-on-mutations 500
  (prop/for-all [[i c] (gen/tuple (gen/choose 0 (dec (count manual-example))) gen/char)]
    (let [mutated (str (subs manual-example 0 i) c (subs manual-example (inc i)))]
      (vector? (reader/problems mutated)))))

(deftest keys-ignore-the-jvm-locale
  (let [original (java.util.Locale/getDefault)]
    (try
      (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr-TR"))
      (is (= {:type :email :value "info@exemplo.com"} (pix-keys/parse "INFO@EXEMPLO.COM")))
      (is (= :evp (:type (pix-keys/parse "123E4567-E12B-12D1-A456-426655440000"))))
      (finally (java.util.Locale/setDefault original)))))
