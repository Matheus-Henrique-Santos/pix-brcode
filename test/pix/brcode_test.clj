(ns pix.brcode-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [pix.brcode :as brcode]
            [pix.crc16 :as crc]
            [pix.tlv :as tlv]))

(defn- field-error [f]
  (try (f) nil
       (catch clojure.lang.ExceptionInfo e
         (let [d (ex-data e)] [(:pix/error d) (:pix/field d)]))))

(defn- sub [tree id sub-id]
  (some #(when (= sub-id (:id %)) (:value %))
        (some #(when (= id (:id %)) (:value %)) tree)))

(defn- top [tree id]
  (some #(when (= id (:id %)) (:value %)) tree))

(deftest bacen-manual-example
  (is (= (str "00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-426655440000"
              "5204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***63041D3D")
         (brcode/static-code {:key "123e4567-e12b-12d1-a456-426655440000"
                              :name "Fulano de Tal"
                              :city "BRASILIA"}))))

(deftest static-with-amount-txid-and-description
  (testing "CRC conferido com implementação independente"
    (is (= (str "00020126500014br.gov.bcb.pix0111529982247250213Cafe da manha"
                "52040000530398654071234.505802BR5913Joao da Silva6009Sao Paulo"
                "62120508PEDIDO426304619E")
           (brcode/static-code {:key "529.982.247-25"
                                :name "João da Silva"
                                :city "São Paulo"
                                :amount-cents 123450
                                :txid "PEDIDO42"
                                :description "Café da manhã"})))))

(deftest dynamic
  (is (= (str "00020101021226550014br.gov.bcb.pix2533pix.exemplo.com.br/qr/v2/9d36b84f"
              "520400005303986540510.005802BR5912Loja Exemplo6008Curitiba62070503***63043FF2")
         (brcode/dynamic-code {:url "https://pix.exemplo.com.br/qr/v2/9d36b84f"
                               :name "Loja Exemplo"
                               :city "Curitiba"
                               :amount-cents 1000}))))

(deftest normalization
  (let [tree (tlv/decode-tree
              (brcode/static-code {:key "fulano@exemplo.com"
                                   :name "  Maria   Conceição de Albuquerque Neta "
                                   :city "São José dos Campos"}))]
    (is (= "Maria Conceicao de Albuqu" (top tree "59")))
    (is (= "Sao Jose dos Ca" (top tree "60")))))

(deftest amounts
  (is (= "0.01" (brcode/format-amount 1)))
  (is (= "1000000.00" (brcode/format-amount 100000000)))
  (is (= [:invalid-field :amount-cents] (field-error #(brcode/format-amount 0))))
  (is (= [:invalid-field :amount-cents] (field-error #(brcode/format-amount -5))))
  (is (= [:invalid-field :amount-cents] (field-error #(brcode/format-amount 1.5))))
  (is (= [:invalid-field :amount-cents] (field-error #(brcode/format-amount 10000000000000)))))

(deftest invalid-input
  (let [base {:key "52998224725" :name "Fulano" :city "Recife"}]
    (is (= [:invalid-field :key] (field-error #(brcode/static-code (assoc base :key "123")))))
    (is (= [:invalid-field :name] (field-error #(brcode/static-code (assoc base :name "   ")))))
    (is (= [:invalid-field :city] (field-error #(brcode/static-code (dissoc base :city)))))
    (is (= [:invalid-field :txid] (field-error #(brcode/static-code (assoc base :txid "com espaço")))))
    (is (= [:invalid-field :txid] (field-error #(brcode/static-code (assoc base :txid (apply str (repeat 26 "a")))))))
    (is (= [:invalid-field :description]
           (field-error #(brcode/static-code (assoc base :description (apply str (repeat 80 "x")))))))
    (is (= [:invalid-field :url]
           (field-error #(brcode/dynamic-code (assoc base :url "http://inseguro.com/qr")))))
    (is (= [:invalid-field :url]
           (field-error #(brcode/dynamic-code (assoc base :url (str "a.com/" (apply str (repeat 80 "x"))))))))))

(def gen-alnum (gen/not-empty gen/string-alphanumeric))

(def gen-static
  (gen/hash-map :key (gen/fmap str gen/uuid)
                :name gen-alnum
                :city gen-alnum
                :amount-cents (gen/one-of [(gen/return nil) (gen/choose 1 1000000000)])
                :txid (gen/one-of [(gen/return nil)
                                   (gen/fmap #(subs % 0 (min 25 (count %))) gen-alnum)])))

(defspec generated-static-codes-are-valid-and-carry-the-input 200
  (prop/for-all [data gen-static]
    (let [code (brcode/static-code data)
          body (subs code 0 (- (count code) 4))
          tree (tlv/decode-tree code)]
      (and (= (crc/crc16 body) (subs code (- (count code) 4)))
           (= (:key data) (sub tree "26" "01"))
           (= (some-> (:amount-cents data) brcode/format-amount) (top tree "54"))
           (= (or (:txid data) "***") (sub tree "62" "05"))))))
