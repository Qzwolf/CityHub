"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const path = require("node:path");

const projectRoot = path.resolve(__dirname, "../../..");
const staticRoot = path.join(projectRoot, "src/main/resources/static/shop/agent");
const core = require(path.join(staticRoot, "core.js"));
const renderer = require(path.join(staticRoot, "render.js"));
const fixtures = require(path.join(staticRoot, "fixtures.json"));

class FakeNode {
  constructor(tag) {
    this.tag = tag;
    this.className = "";
    this.textContent = "";
    this.children = [];
    this.dataset = {};
    this.hidden = false;
  }
  appendChild(child) { this.children.push(child); return child; }
  append(...children) { children.forEach((child) => this.children.push(child)); }
  replaceChildren(...children) { this.children = children; }
}

global.document = {
  createElement: (tag) => new FakeNode(tag),
  createTextNode: (text) => {
    const node = new FakeNode("#text");
    node.textContent = text;
    return node;
  }
};

function allText(node) {
  return [node.textContent].concat(node.children.map(allText)).join(" ");
}

test("success fixture renders shop cards with Java yuan and score units", () => {
  const response = core.normalizeChatResponse(fixtures.success.body);
  const container = new FakeNode("div");
  renderer.renderRecommendations(response.recommendations, container);
  assert.equal(container.children.length, 2);
  assert.match(allText(container), /103茶餐厅/);
  assert.match(allText(container), /¥80\/人/);
  assert.match(allText(container), /4.5 分/);
});

test("rule voucher card displays returned fen amounts without arithmetic", () => {
  const response = core.normalizeRuleResponse(fixtures["rule-coupon"].body);
  const section = new FakeNode("section");
  const container = new FakeNode("div");
  renderer.renderVoucher(response.voucher, section, container);
  const text = allText(container);
  assert.equal(section.hidden, false);
  assert.match(text, /支付 ¥47\.50/);
  assert.match(text, /抵扣 ¥50\.00/);
  assert.match(text, /优惠（Java 返回）¥2\.50/);
});

test("tool failure steps remain visibly marked in the evidence panel", () => {
  const response = core.normalizeChatResponse(fixtures["tool-failure"].body);
  const container = new FakeNode("ol");
  renderer.renderSteps(response.steps, container);
  assert.equal(container.children[0].className, "step step-failed");
  assert.match(allText(container), /SHOP_SEARCH_FAILED/);
});

test("untrusted model and tool text is stored as textContent, not HTML", () => {
  const response = core.normalizeChatResponse({
    conversationId: "x",
    answer: "<img src=x onerror=alert(1)>",
    recommendations: [{
      id: 9, name: "<script>alert(1)</script>", address: "<b>address</b>",
      avgPrice: 1, score: 10, openHours: "<i>hours</i>"
    }],
    steps: [{ tool: "<svg onload=alert(1)>", status: "success", detail: "<img>" }],
    degraded: false
  });
  const container = new FakeNode("div");
  renderer.renderRecommendations(response.recommendations, container);
  const card = container.children[0];
  assert.equal(card.children[0].textContent, "<script>alert(1)</script>");
  assert.equal(card.children[0].innerHTML, undefined);
  assert.equal(card.children[0].tag, "h3");
});
