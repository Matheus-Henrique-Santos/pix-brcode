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
| B | Geração de BR Code estático e dinâmico | ✅ |
| C | Leitura e validação com erro por campo | ✅ |
| D | API HTTP (Reitit), PNG do QR Code, Docker | ✅ |
| E | Revisão final e "rodar no PC" | ⏳ |

## API HTTP

```bash
clojure -M:run          # sem Docker: http://localhost:8070 (porta pela variável PORT)
clojure -T:build uber   # target/pix-brcode.jar
```

| Método | Rota | O que faz |
| ------ | ---- | --------- |
| POST | `/v1/brcode` | Gera o copia e cola (`type`: `static` ou `dynamic`) |
| POST | `/v1/brcode/parse` | Lê e valida; 422 com todos os problemas por campo |
| POST | `/v1/brcode/qr` | PNG do QR Code (`size` 128–1024, padrão 320) |
| GET | `/openapi.json` | Especificação OpenAPI 3.1 (com descrições e exemplos) |
| GET | `/docs` | Swagger UI para testar a API no navegador |
| GET | `/health` | `{"status":"UP"}` |

```bash
# gera (estático; para dinâmico: "type":"dynamic","url":"psp.exemplo.com/qr/v2/abc")
payload=$(curl -s localhost:8070/v1/brcode -H 'content-type: application/json' \
  -d '{"type":"static","key":"fulano@exemplo.com","name":"Fulano","city":"Recife","amountCents":1050,"txid":"PEDIDO42"}' \
  | jq -r .payload)

# lê e valida
curl -s localhost:8070/v1/brcode/parse -H 'content-type: application/json' -d "{\"payload\":\"$payload\"}"
# {"type":"static","key":"fulano@exemplo.com","keyType":"email","amountCents":1050,…,"reusable":true}

# desenha (resposta binária image/png)
curl -s localhost:8070/v1/brcode/qr -H 'content-type: application/json' \
  -d "{\"payload\":\"$payload\",\"size\":400}" -o pix.png
```

Erros seguem um formato só: `{"code": "...", "problems": [{"field", "code", "message"}]}`.
`400 invalid_request` para corpo fora do schema (campo desconhecido, tipo errado, JSON
malformado), `413 payload_too_large` para corpo acima de 8 KB e `422` para regra do BR Code
(`invalid_field` ao gerar, `invalid_code` ao ler). `field` vem sempre em camelCase, como no JSON
(`amountCents`, `merchantAccount`). Campo que não vale para o tipo é recusado em vez de ignorado:
`url` no estático, `key`/`txid` no dinâmico → `422` com `not_allowed_for_type`. Ao ler, o txid
(62.05) precisa ser `***` ou ter de 1 a 25 letras/dígitos.
Dinheiro trafega sempre em centavos inteiros (`amountCents`).

| HTTP | `code` | `problems[].code` mais comuns |
|---|---|---|
| 400 | `invalid_request` | `invalid_value` (mensagem em português: "campo obrigatório", "campo não permitido", "deve ter no máximo 25 caracteres"…), `malformed_json` |
| 404 / 405 | `not_found` / `method_not_allowed` | — (rota ou método inexistente) |
| 413 | `payload_too_large` | `payload_too_large` |
| 422 | `invalid_field` (gerar) | `invalid_value`, `not_allowed_for_type` |
| 422 | `invalid_code` (ler) | `crc_mismatch`, `crc_missing`, `invalid_key`, `non_canonical_key`, `missing_pix_account`, `key_and_url`, `invalid_charset`, `too_long`, `missing`, `invalid_value`, `duplicate_field` |
| 500 | `internal_error` | — (nunca esperado: coberto por testes de propriedade) |

## Rodar localmente

Só precisa do Docker (a imagem compila o uberjar; não é preciso instalar Java nem Clojure).
A API sobe em `http://localhost:8070` (porta em `.env`, publicada só em 127.0.0.1) e é
pública, sem login.

**Windows** (PowerShell + Docker Desktop com WSL2):

```powershell
git clone https://github.com/Matheus-Henrique-Santos/pix-brcode.git
cd pix-brcode
.\dev.ps1                 # sobe, espera o /health e imprime as URLs
.\dev.ps1 -Acao Status    # Down | Reset | Logs | Status
```

Se o Windows recusar com "a execução de scripts foi desabilitada", libere scripts locais
para o seu usuário uma vez (`Set-ExecutionPolicy -Scope CurrentUser RemoteSigned`) ou rode
`powershell -ExecutionPolicy Bypass -File .\dev.ps1`.

**WSL / Linux**:

```bash
git clone https://github.com/Matheus-Henrique-Santos/pix-brcode.git ~/pix-brcode
cd ~/pix-brcode
./dev.sh                  # up | down | reset | logs | status
```

Os scripts conferem se o Docker está rodando e se a porta está livre (mensagem clara se
outro processo estiver nela) e avisam se, no WSL, o projeto estiver em `/mnt/c` (lento).
O CI roda o `./dev.sh` de verdade e faz gerar → ler → desenhar pela API.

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

### Gerar um BR Code

```clojure
(require '[pix.brcode :as brcode])

;; Estático: chave Pix, valor opcional (em centavos), txid e descrição opcionais
(brcode/static-code {:key          "529.982.247-25"   ; CPF, CNPJ, e-mail, +55… ou EVP
                     :name         "João da Silva"    ; vira "Joao da Silva" (≤ 25)
                     :city         "São Paulo"        ; vira "Sao Paulo" (≤ 15)
                     :amount-cents 123450             ; R$ 1.234,50 → "1234.50"
                     :txid         "PEDIDO42"
                     :description  "Café da manhã"})
;; => "00020126500014br.gov.bcb.pix0111529982247250213Cafe da manha5204…6304619E"

;; Dinâmico: aponta para a cobrança publicada pelo PSP (campo 01 = 12)
(brcode/dynamic-code {:url  "https://pix.exemplo.com.br/qr/v2/9d36b84f"
                      :name "Loja Exemplo" :city "Curitiba" :amount-cents 1000})
```

Chaves são validadas e normalizadas: CPF e CNPJ com dígito verificador (inclusive o
CNPJ alfanumérico da Receita, vigente a partir de 2026), e-mail até 77 caracteres,
telefone `+55DDNNNNNNNNN` e chave aleatória (UUID). Nome e cidade perdem acentos e são
truncados nos limites do manual. Erros vêm como `ex-info` com
`{:pix/error :invalid-field, :pix/field :key}` (ou `:name`, `:city`, `:amount-cents`,
`:txid`, `:description`, `:url`).

### Ler e validar um BR Code

```clojure
(require '[pix.reader :as reader])

(reader/parse "00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-4266554400005204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***63041D3D")
;; => {:type :static, :key "123e4567-e12b-12d1-a456-426655440000", :key-type :evp,
;;     :name "Fulano de Tal", :city "BRASILIA", :txid "***", :reusable? true}

(reader/problems "…5303840…5802US…6304ABCD")
;; => [{:field :crc,      :code :crc-mismatch,  :message "CRC ABCD não confere com o conteúdo (esperado …)"}
;;     {:field :currency, :code :invalid-value, :message "Campo 53 (moeda) deve ser 986 (BRL)"}
;;     {:field :country,  :code :invalid-value, :message "Campo 58 (país) deve ser BR"}]
```

`problems` devolve todos os erros de uma vez (vetor vazio = válido); `parse` devolve os
dados ou lança `ex-info` com `:pix/problems`. São conferidos: TLV bem formado, `00 = 01`
no início, CRC no fim, conta Pix em qualquer template 26–51 com o GUI do Pix, chave válida
(estático) ou URL (dinâmico), MCC, moeda 986, valor com ponto decimal, país BR, nome e
cidade, campos repetidos, e os limites do manual (nome ≤ 25, cidade ≤ 15, URL sem esquema
≤ 77, só ASCII, 62.05 obrigatório). A chave tem de estar no formato do DICT: `529.982.247-25`
ou e-mail em maiúsculas são apontados como `non_canonical_key` (o `/qr` só desenha código válido).

### TLV e CRC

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

- **Valor em centavos (inteiro)**: nada de `double` para dinheiro; o texto `"1234.50"`
  só existe no payload.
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
