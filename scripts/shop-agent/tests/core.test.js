"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const projectRoot = path.resolve(__dirname, "../../..");
const core = require(path.join(projectRoot, "src/main/resources/static/shop/agent/core.js"));
const fixtures = JSON.parse(fs.readFileSync(
  path.join(projectRoot, "src/main/resources/static/shop/agent/fixtures.json"), "utf8"));

test("all chat fixtures satisfy the public response contract", () => {
  ["success", "coupon", "empty", "not-configured", "invalid-request", "tool-failure", "multi-turn"]
    .forEach((name) => {
      const response = core.normalizeChatResponse(fixtures[name].body);
      assert.equal(typeof response.answer, "string", name);
      assert.ok(Array.isArray(response.recommendations), name);
      assert.ok(Array.isArray(response.steps), name);
    });
});

test("rule fixture preserves Java amounts without recalculating savings", () => {
  const response = core.normalizeRuleResponse(fixtures["rule-coupon"].body);
  assert.equal(response.voucher.payValue, 4750);
  assert.equal(response.voucher.actualValue, 5000);
  assert.equal(response.voucher.saving, 250);
  assert.equal(response.recommendations[0].avgPrice, 80);
});

test("response phases distinguish normal, empty, degraded, invalid and tool failure", () => {
  const state = core.createInitialState("/agent/shop/chat");
  const phase = (name) => core.applyResponse(
    state, core.normalizeChatResponse(fixtures[name].body)).phase;
  assert.equal(phase("success"), core.PHASE.SUCCESS);
  assert.equal(phase("coupon"), core.PHASE.SUCCESS);
  assert.equal(phase("empty"), core.PHASE.EMPTY);
  assert.equal(phase("not-configured"), core.PHASE.DEGRADED);
  assert.equal(phase("invalid-request"), core.PHASE.INVALID_REQUEST);
  assert.equal(phase("tool-failure"), core.PHASE.TOOL_ERROR);
});

test("conversation id is retained across turns and updated from server response", () => {
  const initial = core.createInitialState("/agent/shop/chat");
  const first = core.applyResponse(initial, core.normalizeChatResponse(fixtures.success.body));
  const second = core.applyResponse(first, core.normalizeChatResponse(fixtures["multi-turn"].body));
  assert.equal(first.conversationId, "demo-001");
  assert.equal(second.conversationId, "demo-001");
});

test("401 and timeout failures do not leak stale recommendations", () => {
  const answered = core.applyResponse(
    core.createInitialState("/agent/shop/chat"),
    core.normalizeChatResponse(fixtures.success.body));
  const unauthorized = core.applyFailure(answered, core.failureFromHttp(401, {}));
  assert.equal(unauthorized.phase, core.PHASE.AUTH_REQUIRED);
  assert.deepEqual(unauthorized.recommendations, []);
  const timeoutError = new Error("late");
  timeoutError.name = "TimeoutError";
  const timedOut = core.applyFailure(answered, core.failureForException(timeoutError));
  assert.equal(timedOut.phase, core.PHASE.TIMEOUT);
  assert.deepEqual(timedOut.recommendations, []);
});

test("malformed payloads become explicit protocol errors", () => {
  assert.throws(() => core.normalizeChatResponse({ answer: "x", recommendations: null, steps: [] }),
    { name: "ProtocolError" });
  assert.throws(() => core.normalizeChatResponse(null), { name: "ProtocolError" });
  assert.throws(() => core.normalizeRuleResponse({ success: true, data: {} }), { name: "ProtocolError" });
});

test("formatters only present Java units", () => {
  assert.equal(core.formatYuan(80), "¥80/人");
  assert.equal(core.formatFen(4750), "¥47.50");
  assert.equal(core.formatFen(5000), "¥50.00");
  assert.equal(core.formatScore(45), "4.5 分");
});
