(function (root, factory) {
  const core = typeof module === "object" && module.exports ? require("./core.js") : root.CityHubAgentCore;
  const renderer = factory(core);
  if (typeof module === "object" && module.exports) module.exports = renderer;
  else root.CityHubAgentRenderer = renderer;
})(typeof globalThis !== "undefined" ? globalThis : this, function (core) {
  "use strict";

  function make(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function placeholder(text) {
    return make("p", "empty-state", text);
  }

  function renderRecommendations(recommendations, container) {
    container.replaceChildren();
    if (!recommendations.length) {
      container.appendChild(placeholder("当前没有可展示的门店。"));
      return;
    }
    recommendations.forEach(function (shop) {
      const card = make("article", "card");
      card.dataset.shopId = shop.id;
      card.appendChild(make("h3", "", shop.name));
      card.appendChild(make("p", "", shop.address || "地址未提供"));
      const facts = make("div", "facts");
      facts.appendChild(make("span", "fact", core.formatYuan(shop.avgPrice)));
      facts.appendChild(make("span", "fact", core.formatScore(shop.score)));
      if (shop.openHours) facts.appendChild(make("span", "fact", shop.openHours));
      card.appendChild(facts);
      container.appendChild(card);
    });
  }

  function renderVoucher(voucher, section, container) {
    container.replaceChildren();
    section.hidden = !voucher;
    if (!voucher) return;
    const card = make("article", "card voucher-card");
    card.dataset.voucherId = voucher.id || "";
    card.appendChild(make("h3", "", voucher.title));
    if (voucher.subTitle) card.appendChild(make("p", "", voucher.subTitle));
    const facts = make("div", "facts");
    facts.appendChild(make("span", "fact", "支付 " + core.formatFen(voucher.payValue)));
    facts.appendChild(make("span", "fact", "抵扣 " + core.formatFen(voucher.actualValue)));
    facts.appendChild(make("span", "fact", "优惠（Java 返回）" + core.formatFen(voucher.saving)));
    if (voucher.stock !== null && voucher.stock !== undefined) {
      facts.appendChild(make("span", "fact", "库存 " + voucher.stock));
    }
    card.appendChild(facts);
    if (voucher.rules) card.appendChild(make("p", "", "使用规则：" + voucher.rules));
    container.appendChild(card);
  }

  function renderSteps(steps, container) {
    container.replaceChildren();
    if (!steps.length) {
      const item = make("li", "empty-state", "本次响应没有工具步骤。");
      container.appendChild(item);
      return;
    }
    steps.forEach(function (step) {
      const item = make("li", "step step-" + step.status);
      const title = make("strong", "", step.tool);
      const status = make("span", "fact", step.status);
      item.append(title, document.createTextNode(" "), status);
      if (step.detail) item.appendChild(make("p", "step-detail", step.detail));
      container.appendChild(item);
    });
  }

  function renderEvidence(state, elements) {
    renderRecommendations(state.recommendations || [], elements.recommendations);
    renderVoucher(state.voucher || null, elements.voucherSection, elements.voucherCard);
    renderSteps(state.steps || [], elements.steps);
  }

  return Object.freeze({
    renderEvidence: renderEvidence,
    renderRecommendations: renderRecommendations,
    renderVoucher: renderVoucher,
    renderSteps: renderSteps
  });
});
