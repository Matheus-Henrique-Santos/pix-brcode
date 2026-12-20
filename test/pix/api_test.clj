(ns pix.api-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [jsonista.core :as json]
            [malli.generator :as mg]
            [pix.api :as api]
            [pix.crc16])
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

(deftest truncation-warnings
  (let [resp (call :post "/v1/brcode" {:type "static" :key "529.982.247-25"
                                       :name "Oficina Mecânica Torque e Filhos Ltda"
                                       :city "São José dos Campos"})
        parsed (call :post "/v1/brcode/parse" {:payload (get-in resp [:body :payload])})]
    (is (= 200 (:status resp)))
    (is (= [{:field "name" :code "truncated" :value "Oficina Mecanica Torque e"
             :message "Nome do recebedor cortado em 25 caracteres: \"Oficina Mecanica Torque e\""}
            {:field "city" :code "truncated" :value "Sao Jose dos Ca"
             :message "Cidade cortada em 15 caracteres: \"Sao Jose dos Ca\""}]
           (get-in resp [:body :warnings])))
    (is (= ["Oficina Mecanica Torque e" "Sao Jose dos Ca"]
           ((juxt :name :city) (:body parsed)))))
  (testing "sem corte, sem warnings; NBSP no nome vira espaço no payload"
    (let [resp (call :post "/v1/brcode" {:type "static" :key "529.982.247-25"
                                         :name "Ana\u00A0Souza" :city "Recife"})]
      (is (not (contains? (:body resp) :warnings)))
      (is (= "Ana Souza" (get-in (call :post "/v1/brcode/parse" {:payload (get-in resp [:body :payload])})
                                 [:body :name]))))))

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
             (:body (call :post "/v1/brcode/parse" {:payload payload}))))))
  (testing "Pix Automático só com a autorização (exemplo do manual)"
    (let [payload (str "00020126180014br.gov.bcb.pix5204000053039865802BR5913Fulano de Tal6008BRASILIA"
                       "62070503***80740014br.gov.bcb.pix2552pix.example.com/rec/"
                       "2353c790eefb11eaadc10242ac1200026304F2DA")]
      (is (= {:type "recurrence" :name "Fulano de Tal" :city "BRASILIA" :txid "***" :reusable true
              :recurrenceUrl "pix.example.com/rec/2353c790eefb11eaadc10242ac120002"}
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

(deftest body-limit
  (testing "corpo de 9 KB → 413 sem chegar à rota"
    (let [resp (call :post "/v1/brcode/parse" {:payload (apply str (repeat 9216 "x"))})]
      (is (= 413 (:status resp)))
      (is (= "payload_too_large" (get-in resp [:body :code])))))
  (testing "Content-Length declarado acima do limite → 413 sem ler o corpo"
    (let [resp (api/app (-> (request :post "/v1/brcode/parse" {:payload manual-example})
                            (assoc-in [:headers "content-length"] "100000")))]
      (is (= 413 (:status resp)))))
  (testing "corpo no limite segue para a validação normal"
    (is (= 200 (:status (call :post "/v1/brcode/parse" {:payload manual-example}))))))

(deftest fields-that-do-not-belong-to-the-type
  (let [resp (call :post "/v1/brcode" {:type "static" :key "52998224725" :url "psp.com/x"
                                       :name "A" :city "B"})]
    (is (= 422 (:status resp)))
    (is (= [{:field "url" :code "not_allowed_for_type"}]
           (mapv #(select-keys % [:field :code]) (get-in resp [:body :problems])))))
  (let [resp (call :post "/v1/brcode" {:type "dynamic" :url "psp.com/x" :key "52998224725"
                                       :txid "ABC" :name "A" :city "B"})]
    (is (= 422 (:status resp)))
    (is (= #{"key" "txid"} (set (map :field (get-in resp [:body :problems]))))))
  (testing "descrição no dinâmico sumia em silêncio"
    (let [resp (call :post "/v1/brcode" {:type "dynamic" :url "psp.com/qr/1" :name "Loja" :city "Natal"
                                         :description "Mesa 4"})]
      (is (= 422 (:status resp)))
      (is (= [{:field "description" :code "not_allowed_for_type"}]
             (mapv #(select-keys % [:field :code]) (get-in resp [:body :problems])))))))

(deftest parse-shows-the-withdrawal-facilitator
  (let [payload "00020126450014br.gov.bcb.pix0111529982247250308123456785204000053039865802BR5906Fulano6006Recife62070503***630418F2"]
    (is (= {:type "static" :key "52998224725" :withdrawalFacilitator "12345678"}
           (select-keys (:body (call :post "/v1/brcode/parse" {:payload payload}))
                        [:type :key :withdrawalFacilitator])))))

(deftest only-json-is-accepted
  (let [resp (api/app (-> (request :post "/v1/brcode/parse" {:payload manual-example})
                          (assoc-in [:headers "content-type"] "application/edn")
                          (assoc :body (ByteArrayInputStream. (.getBytes "{1 2}" "UTF-8")))))]
    (is (= 400 (:status resp))))
  (testing "nome do campo desconhecido sai inteiro"
    (is (= ["a/b"] (->> (call :post "/v1/brcode" {:type "static" :key "52998224725" :name "A" :city "B" "a/b" 1})
                        :body :problems (map :field))))))

(deftest problem-fields-are-camel-case
  (let [sem-conta (str "000201" "5204000053039865802BR5901A6001B62070503***6304")
        payload   (str sem-conta (pix.crc16/crc16 sem-conta))
        fields    (set (map :field (get-in (call :post "/v1/brcode/parse" {:payload payload}) [:body :problems])))]
    (is (contains? fields "merchantAccount"))
    (is (every? #(re-matches #"[a-z][A-Za-z0-9]*" %) fields))))

(defspec create-never-answers-500 200
  (prop/for-all [body (mg/generator api/CreateRequest)]
    (contains? #{200 422} (:status (call :post "/v1/brcode" body)))))

(def ^:private gen-payload
  "Textos aleatórios e mutações de um BR Code válido (troca um caractere, corta o fim)."
  (gen/one-of [gen/string
               gen/string-ascii
               (gen/fmap (fn [[i c]] (str (subs manual-example 0 i) c (subs manual-example (inc i))))
                         (gen/tuple (gen/choose 0 (dec (count manual-example))) gen/char))
               (gen/fmap #(subs manual-example 0 %) (gen/choose 0 (count manual-example)))]))

(defspec parse-never-answers-500 300
  (prop/for-all [payload gen-payload]
    (contains? #{200 422} (:status (call :post "/v1/brcode/parse" {:payload payload})))))

(deftest schema-errors-in-portuguese
  (let [resp (call :post "/v1/brcode" {:type "outro" :name "" :amountCents 0 :extra 1})
        by-field (into {} (map (juxt :field :message)) (get-in resp [:body :problems]))]
    (is (= 400 (:status resp)))
    (is (= "deve ser um de: static, dynamic" (by-field "type")))
    (is (= "deve ter no mínimo 1 caractere(s)" (by-field "name")))
    (is (= "campo obrigatório" (by-field "city")))
    (is (= "deve ser no mínimo 1" (by-field "amountCents")))
    (is (= "campo não permitido" (by-field "extra")))))

(deftest openapi-and-swagger-ui
  (let [spec (:body (call :get "/openapi.json"))
        qr   (get-in spec [:paths (keyword "/v1/brcode/qr") :post :responses])]
    (is (= "3.1.0" (:openapi spec)))
    (is (contains? (get-in qr [(keyword "200") :content]) :image/png))
    (is (every? #(contains? qr (keyword %)) ["400" "413" "422" "500"]))
    (is (str/includes? (pr-str spec) "PEDIDO42") "exemplo do corpo de criação na especificação"))
  (let [docs (api/app {:request-method :get :uri "/docs/index.html"})]
    (is (= 200 (:status docs)))))
