(ns pix.crc16
  "CRC16-CCITT-FALSE, o checksum exigido no campo 63 do BR Code Pix.

  Parâmetros (manual do BR Code do Bacen): polinômio 0x1021, valor inicial
  0xFFFF, sem reflexão de entrada/saída e sem XOR final. O CRC é calculado
  sobre todo o payload até o \"6304\" inclusive e representado em 4 dígitos
  hexadecimais maiúsculos.")

(def ^:private polynomial 0x1021)
(def ^:private initial 0xFFFF)

(defn- step
  "Processa um byte (0–255) sobre o CRC acumulado."
  [crc b]
  (loop [crc (bit-xor crc (bit-shift-left b 8))
         i   0]
    (if (= i 8)
      crc
      (recur (bit-and 0xFFFF
                      (if (bit-test crc 15)
                        (bit-xor (bit-shift-left crc 1) polynomial)
                        (bit-shift-left crc 1)))
             (inc i)))))

(defn checksum
  "CRC16-CCITT-FALSE dos bytes UTF-8 de `s`, como inteiro (0–65535)."
  ^long [^String s]
  (reduce (fn [crc b] (step crc (bit-and b 0xFF)))
          initial
          (.getBytes s "UTF-8")))

(defn crc16
  "CRC16-CCITT-FALSE de `s` em 4 dígitos hexadecimais maiúsculos.

  (crc16 \"123456789\") ;=> \"29B1\""
  [^String s]
  (format "%04X" (checksum s)))
