(ns pix.api-test
  (:require [clojure.test :refer [deftest is testing]]
            [jsonista.core :as json]
            [pix.api :as api])
  (:import (com.google.zxing BinaryBitmap)
           (com.google.zxing.client.j2se BufferedImageLuminanceSource)
           (com.google.zxing.common HybridBinarizer)
           (com.google.zxing.qrcode QRCodeReader)
           (java.io ByteArrayInputStream InputStream)
           (javax.imageio ImageIO)))

(def manual-example
  (str "00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-426655440000"
       "5204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***63041D3D"))

(defn- request [method uri body]
  (cond-> {:request-method method
           :uri uri
           :headers {"accept" "application/json"}}
    body (-> (assoc-in [:headers "content-type"] "application/json")
             (assoc :body (ByteArrayInputStream.
                           (.getBytes (if (string? body) body (json/write-value-as-string body))
                                      "UTF-8"))))))

(defn- call
  "Chama a app em memória e devolve {:status :headers :body} com JSON decodificado."
  ([method uri] (call method uri nil))
  ([method uri body]
   (let [resp (api/app (request method uri body))
         raw  (:body resp)
         png? (= "image/png" (get-in resp [:headers "Content-Type"]))]
     (assoc resp :body
            (cond
              png?                      (.readAllBytes ^InputStream raw)
              (instance? InputStream raw) (json/read-value (slurp raw) json/keyword-keys-object-mapper)
              (string? raw)             (json/read-value raw json/keyword-keys-object-mapper)
              :else                     raw)))))

(defn- decode-qr [^bytes png]
  (let [image  (ImageIO/read (ByteArrayInputStream. png))
        bitmap (BinaryBitmap. (HybridBinarizer. (BufferedImageLuminanceSource. image)))]
    (.getText (.decode (QRCodeReader.) bitmap))))

(deftest health
  (is (= {:status 200 :body {:status "UP"}}
         (select-keys (call :get "/health") [:status :body]))))

(deftest generate-then-parse
  (let [created (call :post "/v1/brcode" {:type "static"
                                          :key "123e4567-e12b-12d1-a456-426655440000"
                                          :name "Fulano de Tal"
                                          :city "BRASILIA"})]
    (is (= 200 (:status created)))
    (is (= manual-example (get-in created [:body :payload]))))
  (let [payload (get-in (call :post "/v1/brcode" {:type "static" :key "529.982.247-25"
                                                  :name "João" :city "Recife"
                                                  :amountCents 1050 :txid "ABC1"})
                        [:body :payload])
        parsed  (call :post "/v1/brcode/parse" {:payload payload})]
    (is (= 200 (:status parsed)))
    (is (= {:type "static" :key "52998224725" :keyType "cpf" :amountCents 1050
            :name "Joao" :city "Recife" :txid "ABC1" :reusable true}
           (:body parsed))))
  (testing "dinâmico"
    (let [payload (get-in (call :post "/v1/brcode" {:type "dynamic"
                                                    :url "https://psp.exemplo.com/qr/v2/abc"
                                                    :name "Loja" :city "Natal"})
                          [:body :payload])]
      (is (= {:type "dynamic" :url "psp.exemplo.com/qr/v2/abc" :name "Loja" :city "Natal"
              :txid "***" :reusable false}
             (:body (call :post "/v1/brcode/parse" {:payload payload})))))))

(deftest errors
  (testing "regra do BR Code → 422 com o campo"
    (let [resp (call :post "/v1/brcode" {:type "static" :key "123" :name "A" :city "B"})]
      (is (= 422 (:status resp)))
      (is (= {:code "invalid_field"
              :problems [{:field "key" :code "invalid_value"
                          :message "Chave Pix inválida (CPF, CNPJ, e-mail, +55 telefone ou EVP)"}]}
             (:body resp)))))
  (testing "payload inválido → 422 com todos os problemas"
    (let [resp (call :post "/v1/brcode/parse" {:payload (str (subs manual-example 0 (- (count manual-example) 4)) "0000")})]
      (is (= 422 (:status resp)))
      (is (= "invalid_code" (get-in resp [:body :code])))
      (is (= [{:field "crc" :code "crc_mismatch"}]
             (mapv #(select-keys % [:field :code]) (get-in resp [:body :problems]))))))
  (testing "corpo fora do schema → 400"
    (let [resp (call :post "/v1/brcode" {:type "static" :name "A" :city "B" :amountCents 1.5 :extra 1})]
      (is (= 400 (:status resp)))
      (is (= "invalid_request" (get-in resp [:body :code])))
      (is (= #{"amountCents" "extra"} (set (map :field (get-in resp [:body :problems])))))))
  (testing "JSON malformado → 400"
    (let [resp (call :post "/v1/brcode/parse" "{\"payload\": ")]
      (is (= 400 (:status resp)))
      (is (= "malformed_json" (get-in resp [:body :problems 0 :code])))))
  (testing "entrada hostil nunca vira 500 (revisão)"
    (doseq [url ["psp.com/cobrança" "psp.com/\u0001x"]]
      (is (= 422 (:status (call :post "/v1/brcode" {:type "dynamic" :url url :name "A" :city "B"}))))))
  (testing "rota inexistente → 404 JSON"
    (is (= {:status 404 :body {:code "not_found" :problems []}}
           (select-keys (call :get "/v1/nada") [:status :body])))))

(deftest qr-code
  (let [resp (call :post "/v1/brcode/qr" {:payload manual-example :size 256})]
    (is (= 200 (:status resp)))
    (is (= "image/png" (get-in resp [:headers "Content-Type"])))
    (is (= manual-example (decode-qr (:body resp)))))
  (is (= 422 (:status (call :post "/v1/brcode/qr" {:payload "000201"}))))
  (is (= 400 (:status (call :post "/v1/brcode/qr" {:payload manual-example :size 10})))))

(deftest openapi-spec
  (let [spec (:body (call :get "/openapi.json"))]
    (is (= "3.1.0" (:openapi spec)))
    (is (= #{"/v1/brcode" "/v1/brcode/parse" "/v1/brcode/qr"}
           (set (map #(subs (str %) 1) (keys (:paths spec))))))))
