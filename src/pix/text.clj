(ns pix.text
  "Normalização de textos livres (nome, cidade, descrição) para o conjunto de
  caracteres aceito no BR Code: ASCII imprimível, sem acentos."
  (:require [clojure.string :as str])
  (:import (java.text Normalizer Normalizer$Form)))

(defn ascii
  "Remove acentos, descarta o que não for ASCII imprimível e colapsa espaços.

  (ascii \"  São   Paulo \") ;=> \"Sao Paulo\""
  [s]
  (-> (Normalizer/normalize (str s) Normalizer$Form/NFD)
      (str/replace #"\p{M}" "")
      (str/replace #"\s+" " ")
      (str/replace #"[^\x20-\x7E]" "")
      str/trim))

(defn truncate
  "Corta `s` em no máximo `n` caracteres, sem deixar espaço no fim."
  [s n]
  (str/trimr (subs s 0 (min n (count s)))))
