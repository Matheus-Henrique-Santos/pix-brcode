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

(def ^:private transliterations
  "Letras e sinais que não se decompõem em letra ASCII + acento (NFD) e sumiriam."
  {\ß "ss" \æ "ae" \Æ "AE" \œ "oe" \Œ "OE" \ø "o" \Ø "O" \ł "l" \Ł "L"
   \đ "d" \Đ "D" \þ "th" \Þ "TH" \ð "d" \Ð "D" \ı "i"
   \‘ "'" \’ "'" \‚ "'" \“ "\"" \” "\"" \„ "\"" \– "-" \— "-" \… "..."
   \º "o" \ª "a"})

(defn ascii
  "Remove acentos, translitera letras sem decomposição (ß, æ, ø…) e aspas/travessões
  tipográficos, trata espaços Unicode (NBSP de texto colado de PDF/Word) como espaço,
  descarta o que não for ASCII imprimível e colapsa espaços.

  (ascii \"  São\u00A0  Paulo \") ;=> \"Sao Paulo\""
  [s]
  (-> (Normalizer/normalize (str s) Normalizer$Form/NFD)
      (str/replace #"\p{M}" "")
      (str/escape transliterations)
      (str/replace #"[\s\p{Z}]+" " ")
      (str/replace #"[^\x20-\x7E]" "")
      ;; De novo: um emoji ou símbolo tirado do meio deixa os dois espaços vizinhos juntos.
      (str/replace #" +" " ")
      str/trim))

(defn truncate
  "Corta `s` em no máximo `n` caracteres, sem deixar espaço no fim."
  [s n]
  (str/trimr (subs s 0 (min n (count s)))))

(defn fit
  "Normaliza com `ascii` e corta em `n`; devolve [texto cortado?]."
  [s n]
  (let [v (ascii s)
        t (truncate v n)]
    [t (< (count t) (count v))]))
