(ns pix.text-test
  (:require [clojure.test :refer [deftest is testing]]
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

(deftest fit-reports-truncation
  (is (= ["Oficina Mecanica Torque e" true] (text/fit "Oficina Mecânica Torque e Filhos" 25)))
  (is (= ["Recife" false] (text/fit "Recife" 15)))
  (testing "acento removido não conta como corte"
    (is (= ["Joao" false] (text/fit "João" 25)))))
