"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const path = require("node:path");

const projectRoot = path.resolve(__dirname, "../../..");
const staticRoot = path.join(projectRoot, "src/main/resources/static/shop/agent");
const core = require(path.join(staticRoot, "core.js"));
const api = require(path.join(staticRoot, "api.js"));
const fixtures = require(path.join(staticRoot, "fixtures.json"));

function jsonResponse(status, body) {
  return {
    ok: status >= 200 && status < 300,
    status: status,
    json: async function () { return body; }
  };
}

test("chat request carries authorization, message and conversation id", async () => {
  let captured;
  const client = api.createClient({
    tokenProvider: function () { return "test-token"; },
    fetchImpl: async function (url, init) {
      captured = { url: url, init: init, body: JSON.parse(init.body) };
      return jsonResponse(200, fixtures.success.body);
    }
  });
  const result = await client.sendChat("找茶餐厅", "demo-001");
  assert.equal(captured.url, "/agent/shop/chat");
  assert.equal(captured.init.method, "POST");
  assert.equal(captured.init.headers.authorization, "test-token");
  assert.deepEqual(captured.body, { message: "找茶餐厅", conversationId: "demo-001" });
  assert.equal(result.conversationId, "demo-001");
});

test("rule request uses only message and normalizes Result envelope", async () => {
  let captured;
  const client = api.createClient({
    tokenProvider: function () { return "test-token"; },
    fetchImpl: async function (url, init) {
      captured = { url: url, body: JSON.parse(init.body) };
      return jsonResponse(200, fixtures["rule-coupon"].body);
    }
  });
  const result = await client.sendRule("找茶餐厅有券吗");
  assert.equal(captured.url, "/agent/shop");
  assert.deepEqual(captured.body, { message: "找茶餐厅有券吗" });
  assert.equal(result.voucher.payValue, 4750);
});

test("missing token and invalid token are exposed as auth-required failures", async () => {
  let called = false;
  const withoutToken = api.createClient({
    tokenProvider: function () { return ""; },
    fetchImpl: async function () { called = true; return jsonResponse(200, {}); }
  });
  await assert.rejects(withoutToken.sendChat("hello"), (error) => {
    assert.equal(error.failure.phase, core.PHASE.AUTH_REQUIRED);
    return true;
  });
  assert.equal(called, false);

  const invalidToken = api.createClient({
    tokenProvider: function () { return "expired"; },
    fetchImpl: async function () { return jsonResponse(401, {}); }
  });
  await assert.rejects(invalidToken.sendChat("hello"), (error) => {
    assert.equal(error.failure.phase, core.PHASE.AUTH_REQUIRED);
    assert.equal(error.failure.errorCode, "UNAUTHORIZED");
    return true;
  });
});

test("request timeout aborts fetch and returns TIMEOUT failure", async () => {
  const client = api.createClient({
    timeoutMs: 15,
    tokenProvider: function () { return "test-token"; },
    fetchImpl: function (_url, init) {
      return new Promise(function (_resolve, reject) {
        init.signal.addEventListener("abort", function () {
          const error = new Error("aborted");
          error.name = "AbortError";
          reject(error);
        });
      });
    }
  });
  await assert.rejects(client.sendChat("hello"), (error) => {
    assert.equal(error.failure.phase, core.PHASE.TIMEOUT);
    assert.equal(error.failure.errorCode, "TIMEOUT");
    return true;
  });
});

test("network, server and malformed JSON failures are distinct", async () => {
  const make = (fetchImpl) => api.createClient({
    tokenProvider: function () { return "test-token"; }, fetchImpl: fetchImpl
  });
  await assert.rejects(make(async function () { throw new TypeError("offline"); }).sendChat("x"),
    (error) => error.failure.phase === core.PHASE.NETWORK_ERROR);
  await assert.rejects(make(async function () { return jsonResponse(503, {}); }).sendChat("x"),
    (error) => error.failure.phase === core.PHASE.SERVER_ERROR);
  await assert.rejects(make(async function () {
    return { ok: true, status: 200, json: async function () { throw new SyntaxError("bad"); } };
  }).sendChat("x"), (error) => error.failure.phase === core.PHASE.PROTOCOL_ERROR);
});
