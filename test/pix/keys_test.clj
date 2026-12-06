(ns pix.keys-test
  (:require [clojure.test :refer [deftest is testing]]
            [pix.keys :as keys]))

(deftest cpf
  (is (keys/cpf-valid? "52998224725"))
  (is (not (keys/cpf-valid? "52998224724")))
  (is (not (keys/cpf-valid? "11111111111")))
  (is (= {:type :cpf :value "52998224725"} (keys/parse "529.982.247-25"))))

(deftest cnpj
  (is (keys/cnpj-valid? "11222333000181"))
  (is (not (keys/cnpj-valid? "11222333000182")))
  (testing "CNPJ alfanumérico (exemplo oficial da Receita Federal)"
    (is (keys/cnpj-valid? "12ABC34501DE35"))
    (is (= {:type :cnpj :value "12ABC34501DE35"} (keys/parse "12.abc.345/01de-35"))))
  (is (= {:type :cnpj :value "11222333000181"} (keys/parse "11.222.333/0001-81"))))

(deftest email-phone-evp
  (is (= {:type :email :value "fulano@exemplo.com.br"} (keys/parse " Fulano@Exemplo.com.br ")))
  (is (nil? (keys/parse "fulano@exemplo")))
  (is (nil? (keys/parse (str (apply str (repeat 71 "a")) "@ex.com"))))
  (is (= {:type :phone :value "+5511987654321"} (keys/parse "+55 (11) 98765-4321")))
  (is (= {:type :phone :value "+554133334444"} (keys/parse "+554133334444")))
  (is (nil? (keys/parse "+1415555123")))
  (is (= {:type :evp :value "123e4567-e12b-12d1-a456-426655440000"}
         (keys/parse "123E4567-E12B-12D1-A456-426655440000"))))

(deftest invalid
  (is (nil? (keys/parse nil)))
  (is (nil? (keys/parse "")))
  (is (nil? (keys/parse "qualquer coisa"))))
