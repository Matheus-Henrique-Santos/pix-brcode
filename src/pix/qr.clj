(ns pix.qr
  "Imagem PNG do QR Code de um BR Code (ZXing)."
  (:import (com.google.zxing BarcodeFormat EncodeHintType)
           (com.google.zxing.client.j2se MatrixToImageWriter)
           (com.google.zxing.qrcode QRCodeWriter)
           (com.google.zxing.qrcode.decoder ErrorCorrectionLevel)
           (java.io ByteArrayOutputStream)))

(def min-size 128)
(def max-size 1024)
(def default-size 320)

(defn png
  "Bytes PNG (quadrado de `size` pixels) do QR Code de `payload`.
  Correção de erro M e margem de 2 módulos. Sem CHARACTER_SET: o payload é
  ASCII e o cabeçalho ECI só atrapalharia leitores antigos."
  (^bytes [payload] (png payload default-size))
  (^bytes [^String payload size]
   (let [hints  {EncodeHintType/ERROR_CORRECTION ErrorCorrectionLevel/M
                 EncodeHintType/MARGIN           (int 2)}
         matrix (.encode (QRCodeWriter.) payload BarcodeFormat/QR_CODE
                         (int size) (int size) hints)
         out    (ByteArrayOutputStream.)]
     (MatrixToImageWriter/writeToStream matrix "PNG" out)
     (.toByteArray out))))
