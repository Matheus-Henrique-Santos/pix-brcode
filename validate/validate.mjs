#!/usr/bin/env node
// Validação local do pix-brcode: `./dev.sh validate` ou `.\dev.ps1 Validate`.
import assert from 'node:assert/strict';
import { client, main } from './runner.mjs';

// Exemplo do manual de padrões do Pix (Banco Central).
const MANUAL = '00020126580014br.gov.bcb.pix0136123e4567-e12b-12d1-a456-4266554400005204000053039865802BR5913Fulano de Tal6008BRASILIA62070503***63041D3D';
const ORDER = { type: 'static', key: 'fulano@exemplo.com', name: 'João da Silva', city: 'São Paulo', amountCents: 1050, txid: 'PEDIDO42' };

const flows = [
  {
    name: 'Saúde, contrato OpenAPI e Swagger UI',
    async run({ api }) {
      assert.equal((await api('GET', '/health')).json.status, 'UP');
      const { json } = await api('GET', '/openapi.json');
      assert.deepEqual(Object.keys(json.paths).sort(), ['/v1/brcode', '/v1/brcode/parse', '/v1/brcode/qr']);
      await api('GET', '/docs/index.html');
    },
  },
  {
    name: 'Lê o exemplo do manual do Banco Central',
    async run({ api }) {
      const { json } = await api('POST', '/v1/brcode/parse', { body: { payload: MANUAL } });
      assert.equal(json.keyType, 'evp');
      assert.equal(json.name, 'Fulano de Tal');
      assert.equal(json.amountCents, undefined);
    },
  },
  {
    name: 'Gera um código estático com valor e txid, sem acentos',
    async run({ api, state, save }) {
      const { json } = await api('POST', '/v1/brcode', { body: ORDER });
      assert.match(json.payload, /^000201.*br\.gov\.bcb\.pix.*6304[0-9A-F]{4}$/);
      assert.match(json.payload, /Joao da Silva/);
      state.payload = json.payload;
      save('copia-e-cola.txt', `${json.payload}\n`);
      return json.payload;
    },
  },
  {
    name: 'Lê de volta o código gerado',
    async run({ api, need }) {
      const { json } = await api('POST', '/v1/brcode/parse', { body: { payload: need('payload') } });
      assert.equal(json.type, 'static');
      assert.equal(json.key, ORDER.key);
      assert.equal(json.keyType, 'email');
      assert.equal(json.amountCents, ORDER.amountCents);
      assert.equal(json.txid, ORDER.txid);
    },
  },
  {
    name: 'Desenha o QR Code em PNG',
    async run({ api, need, save }) {
      const { bytes } = await api('POST', '/v1/brcode/qr', { body: { payload: need('payload'), size: 400 } });
      assert.equal(bytes.toString('latin1', 1, 4), 'PNG');
      assert.equal(bytes.readUInt32BE(16), 400, 'largura da imagem');
      save('qr.png', bytes);
      return 'abra qr.png e leia com o app do banco (não confirme: a chave é fictícia)';
    },
  },
  {
    name: 'Gera e lê um código dinâmico (URL do PSP)',
    async run({ api }) {
      const url = 'pix.exemplo.com.br/qr/v2/9d36b84f';
      const body = { type: 'dynamic', url: `https://${url}`, name: 'Loja Exemplo', city: 'Curitiba', amountCents: 1000 };
      const { json } = await api('POST', '/v1/brcode', { body });
      const read = (await api('POST', '/v1/brcode/parse', { body: { payload: json.payload } })).json;
      assert.equal(read.type, 'dynamic');
      assert.ok(read.url.endsWith(url), read.url);
    },
  },
  {
    name: 'Recusa código adulterado, chave inválida e campo desconhecido',
    async run({ api, need }) {
      const tampered = need('payload').replace('PEDIDO42', 'PEDIDO43');
      const codes = (json) => json.problems.map((problem) => problem.code);
      const crc = await api('POST', '/v1/brcode/parse', { body: { payload: tampered }, status: 422 });
      assert.equal(crc.json.code, 'invalid_code');
      assert.ok(codes(crc.json).includes('crc_mismatch'), codes(crc.json).join());
      const key = await api('POST', '/v1/brcode', { body: { ...ORDER, key: '529.982.247-24' }, status: 422 });
      assert.equal(key.json.code, 'invalid_field');
      const extra = await api('POST', '/v1/brcode', { body: { ...ORDER, valor: 10 }, status: 400 });
      assert.equal(extra.json.code, 'invalid_request');
    },
  },
  {
    name: 'Avisa quando o nome é cortado e recusa corpo acima de 8 KB',
    async run({ api }) {
      const long = await api('POST', '/v1/brcode', { body: { ...ORDER, name: 'Oficina Mecânica Torque e Filhos' } });
      assert.deepEqual(long.json.warnings.map((warning) => [warning.field, warning.code]), [['name', 'truncated']]);
      const huge = await api('POST', '/v1/brcode/parse', { body: { payload: 'x'.repeat(9_000) }, status: 413 });
      assert.equal(huge.json.code, 'payload_too_large');
    },
  },
];

await main({
  service: 'pix-brcode',
  defaults: { baseUrl: 'http://localhost:8070' },
  flows,
  makeContext: ({ baseUrl }) => ({ api: client(baseUrl) }),
});
