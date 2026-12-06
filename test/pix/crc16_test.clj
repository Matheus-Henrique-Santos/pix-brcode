(ns pix.crc16-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [pix.crc16 :as crc]))

(def bacen-example
  "Exemplo de BR Code estático do manual do Bacen (chave aleatória, sem valor)."
  (str "00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-426655440000"
       "5204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***6304"))

(deftest check-values
  (testing "valor de verificação do CRC-16/CCITT-FALSE"
    (is (= "29B1" (crc/crc16 "123456789"))))
  (testing "exemplo oficial do manual do BR Code"
    (is (= "1D3D" (crc/crc16 bacen-example))))
  (testing "string vazia devolve o valor inicial"
    (is (= "FFFF" (crc/crc16 ""))))
  (testing "sempre 4 dígitos, com zero à esquerda"
    (is (re-matches #"[0-9A-F]{4}" (crc/crc16 "a")))))

(defspec crc-is-always-four-uppercase-hex 200
  (prop/for-all [s gen/string]
    (boolean (re-matches #"[0-9A-F]{4}" (crc/crc16 s)))))

(defspec crc-detects-single-character-change 200
  (prop/for-all [s (gen/not-empty gen/string-ascii)
                 i gen/nat]
    (let [i       (mod i (count s))
          c       (.charAt ^String s i)
          other   (char (if (= c \a) \b \a))
          changed (str (subs s 0 i) other (subs s (inc i)))]
      (not= (crc/crc16 s) (crc/crc16 changed)))))
