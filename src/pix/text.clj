(ns pix.text
  "Normalização de textos livres (nome, cidade, descrição) para o conjunto de
  caracteres aceito no BR Code: ASCII imprimível, sem acentos."
  (:require [clojure.string :as str])
  (:import (java.text Normalizer Normalizer$Form)
           (java.util Locale)))

(defn upper
  "Maiúsculas independentes do idioma da JVM (com Locale/ROOT; em tr_TR \"i\" viraria \"İ\")."
  ^String [s]
  (.toUpperCase (str s) Locale/ROOT))

(defn lower
  "Minúsculas independentes do idioma da JVM (Locale/ROOT)."
  ^String [s]
  (.toLowerCase (str s) Locale/ROOT))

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
