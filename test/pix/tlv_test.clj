(ns pix.tlv-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [pix.crc16 :as crc]
            [pix.tlv :as tlv]))

(defn- error-type [f]
  (try (f) nil
       (catch clojure.lang.ExceptionInfo e (:pix/error (ex-data e)))))

(deftest field-encoding
  (is (= "000201" (tlv/field 0 "01")))
  (is (= "5802BR" (tlv/field "58" "BR")))
  (is (= (str "01" "99" (apply str (repeat 99 "x")))
         (tlv/field 1 (apply str (repeat 99 "x")))))
  (testing "erros"
    (is (= :invalid-length (error-type #(tlv/field 1 ""))))
    (is (= :invalid-length (error-type #(tlv/field 1 (apply str (repeat 100 "x"))))))
    (is (= :invalid-charset (error-type #(tlv/field 59 "São Paulo"))))
    (is (= :invalid-value (error-type #(tlv/field 59 #_{:clj-kondo/ignore [:type-mismatch]} 42))))
    (is (= :invalid-id (error-type #(tlv/field 100 "x"))))
    (is (= :invalid-id (error-type #(tlv/field "5" "x"))))))

(deftest rebuilds-the-bacen-example
  (let [payload (tlv/encode [[0 "01"]
                             [26 [[0 "br.gov.bcb.pix"]
                                  [1 "123e4567-e12b-12d1-a456-426655440000"]]]
                             [52 "0000"]
                             [53 "986"]
                             [58 "BR"]
                             [59 "Fulano de Tal"]
                             [60 "BRASILIA"]
                             [62 [[5 "***"]]]])
        with-crc (str payload "6304" (crc/crc16 (str payload "6304")))]
    (is (= (str "00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-426655440000"
                "5204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***63041D3D")
           with-crc))))

(deftest decoding
  (is (= [] (tlv/decode "")))
  (is (= [{:id "00" :value "01"} {:id "58" :value "BR"}]
         (tlv/decode "0002015802BR")))
  (testing "erros com posição"
    (is (= :truncated (error-type #(tlv/decode "000"))))
    (is (= :truncated (error-type #(tlv/decode "0005ab"))))
    (is (= :invalid-id (error-type #(tlv/decode "x00201"))))
    (is (= :invalid-length (error-type #(tlv/decode "00a201"))))
    (is (= :invalid-length (error-type #(tlv/decode "0000"))))
    (is (= 6 (:position (try (tlv/decode "0002015899BR")
                             (catch clojure.lang.ExceptionInfo e (ex-data e))))))))

(deftest decoding-templates
  (let [tree (tlv/decode-tree "00020126180014br.gov.bcb.pix62070503***")]
    (is (= {:id "00" :value "01"} (first tree)))
    (is (= [{:id "00" :value "br.gov.bcb.pix"}] (:value (second tree))))
    (is (= [{:id "05" :value "***"}] (:value (nth tree 2)))))
  (testing "erro dentro do template informa o template"
    (let [data (try (tlv/decode-tree "2605ab123")
                    (catch clojure.lang.ExceptionInfo e (ex-data e)))]
      (is (= "26" (:pix/field data)))
      (is (= :invalid-id (:pix/error data))))))

(def gen-id
  (gen/fmap #(format "%02d" %) (gen/choose 0 99)))

(def gen-value
  (gen/fmap str/join
            (gen/vector (gen/fmap char (gen/choose 32 126)) 1 tlv/max-value-length)))

(defspec encode-then-decode-is-identity 300
  (prop/for-all [fields (gen/vector (gen/tuple gen-id gen-value) 0 12)]
    (= (mapv (fn [[id value]] {:id id :value value}) fields)
       (tlv/decode (tlv/encode fields)))))
