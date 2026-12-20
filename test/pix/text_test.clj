(ns pix.text-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [pix.text :as text]))

(deftest ascii-normalization
  (testing "NBSP e outros espaços Unicode viram espaço (texto colado de PDF/Word)"
    (is (= "Sao Paulo" (text/ascii "São Paulo")))
    (is (= "Rio de Janeiro" (text/ascii "Rio de Janeiro")))
    (is (= "Sao Paulo" (text/ascii "  São    Paulo\t"))))
  (testing "letras sem decomposição são transliteradas em vez de sumirem"
    (is (= "Strasse" (text/ascii "Straße")))
    (is (= "Bjorn Ostergaard" (text/ascii "Bjørn Østergaard")))
    (is (= "Lodz" (text/ascii "Łódź")))
    (is (= "Caes Ltda - filial 2o" (text/ascii "Cães Ltda — filial 2º"))))
  (testing "aspas tipográficas viram ASCII"
    (is (= "Bar do 'Ze'" (text/ascii "Bar do ‘Zé’")))))

(deftest symbols-in-the-middle-do-not-leave-double-spaces
  (is (= "Pizza Bar" (text/ascii "Pizza 🍕 Bar")))
  (is (= ["Casa & Cafe Padaria do Ze" false] (text/fit "Casa & Café • Padaria do Zé" 25))))

(defspec ascii-is-idempotent 300
  (prop/for-all [s gen/string]
    (= (text/ascii s) (text/ascii (text/ascii s)))))

(deftest fit-reports-truncation
  (is (= ["Oficina Mecanica Torque e" true] (text/fit "Oficina Mecânica Torque e Filhos" 25)))
  (is (= ["Recife" false] (text/fit "Recife" 15)))
  (testing "acento removido não conta como corte"
    (is (= ["Joao" false] (text/fit "João" 25)))))
