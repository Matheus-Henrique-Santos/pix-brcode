# pix-brcode

Biblioteca e API em **Clojure** para gerar e ler o **BR Code** do Pix — o
texto por trás do QR Code "copia e cola" definido pelo Banco Central
(padrão EMV® QRCPS-MPM).

O problema é pequeno, mas tem tudo o que importa num sistema de pagamento:
um formato binário-textual rígido, checksum, regras por campo e entradas
vindas de fora que não podem ser confiadas. A proposta é resolver bem, com
funções puras, dados simples e testes baseados em propriedades.

## Status

| Fase | Entrega | Status |
| ---- | ------- | ------ |
| A | Projeto, CI, codificação TLV e CRC16 | ✅ |
| B | Geração de BR Code estático e dinâmico | ⏳ |
| C | Leitura e validação com erro por campo | ⏳ |
| D | API HTTP (Reitit), PNG do QR Code, Docker | ⏳ |
| E | Revisão final e "rodar no PC" | ⏳ |

## Como o BR Code funciona

Cada campo é `ID` (2 dígitos) + `TAMANHO` (2 dígitos) + `VALOR`. Alguns campos
são *templates*, cujo valor é outra lista de campos — o `26` carrega o GUI
`br.gov.bcb.pix` e a chave. O payload termina sempre em `6304` + CRC16:

```
00 02 01                      versão do payload
26 58 00 14 br.gov.bcb.pix    conta Pix (template)
      01 36 123e4567-...      chave
52 04 0000                    MCC
53 03 986                     moeda (BRL)
58 02 BR                      país
59 13 Fulano de Tal           nome do recebedor
60 08 BRASILIA                cidade
62 07 05 03 ***               dados adicionais (txid)
63 04 1D3D                    CRC16-CCITT-FALSE
```

## Uso (REPL)

```clojure
(require '[pix.tlv :as tlv] '[pix.crc16 :as crc])

(def payload
  (tlv/encode [[0 "01"]
               [26 [[0 "br.gov.bcb.pix"] [1 "123e4567-e12b-12d1-a456-426655440000"]]]
               [52 "0000"] [53 "986"] [58 "BR"]
               [59 "Fulano de Tal"] [60 "BRASILIA"]
               [62 [[5 "***"]]]]))

(crc/crc16 (str payload "6304"))
;; => "1D3D"

(tlv/decode-tree "00020126180014br.gov.bcb.pix62070503***")
;; => [{:id "00", :value "01"}
;;     {:id "26", :value [{:id "00", :value "br.gov.bcb.pix"}]}
;;     {:id "62", :value [{:id "05", :value "***"}]}]
```

Erros são `ex-info` com `:pix/error` (`:truncated`, `:invalid-id`,
`:invalid-length`, `:invalid-charset`, `:invalid-value`) e a posição ou o campo
afetado, para quem chama montar uma mensagem por campo.

## Decisões

- **Funções puras e dados simples**: o payload vira um vetor de mapas
  `{:id :value}`; nada de objetos ou estado.
- **Ordem preservada**: o CRC depende da ordem dos campos, então `decode`
  devolve vetor, não mapa.
- **Testes por propriedade** (test.check): `decode (encode x) = x` para
  qualquer lista de campos válida, e o CRC detecta qualquer troca de um caractere.
- **CRC conferido com o exemplo oficial** do manual do BR Code (`1D3D`) e com o
  valor de verificação do CRC-16/CCITT-FALSE (`"123456789"` → `29B1`).

## Rodar os testes

Requer Java 21+ (CI usa Temurin 25) e o [Clojure CLI](https://clojure.org/guides/install_clojure).

```bash
clojure -M:test                               # Kaocha + test.check
clj-kondo --lint src test --fail-level warning
```

## Licença

MIT
