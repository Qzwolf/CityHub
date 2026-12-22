(function () {
  "use strict";

  const core = window.CityHubAgentCore;
  const agentApi = window.CityHubAgentApi;
  const renderer = window.CityHubAgentRenderer;
  const params = new URLSearchParams(window.location.search);
  const mockScenario = params.get("mock");
  let state = core.createInitialState("/agent/shop/chat", mockScenario);
  let fixturesPromise = null;
  const liveClient = agentApi.createClient({
    fetchImpl: window.fetch.bind(window),
    timeoutMs: 30000,
    tokenProvider: function () { return elements.token.value; }
  });

  const elements = {
    form: document.getElementById("chatForm"),
    input: document.getElementById("messageInput"),
    send: document.getElementById("sendButton"),
    endpoint: document.getElementById("endpointSelect"),
    tokenArea: document.getElementById("authArea"),
    token: document.getElementById("tokenInput"),
    modeBadge: document.getElementById("modeBadge"),
    mockControl: document.getElementById("mockControl"),
    mockSelect: document.getElementById("mockSelect"),
    newConversation: document.getElementById("newConversationButton"),
    meta: document.getElementById("conversationMeta"),
    messages: document.getElementById("messages"),
    recommendations: document.getElementById("recommendations"),
    steps: document.getElementById("steps"),
    voucherSection: document.getElementById("voucherSection"),
    voucherCard: document.getElementById("voucherCard")
  };

  function isMock() {
    return Boolean(state.mockScenario);
  }

  function loadFixtures() {
    if (!fixturesPromise) {
      fixturesPromise = fetch("fixtures.json").then(function (response) {
        if (!response.ok) throw new Error("无法读取演示夹具");
        return response.json();
      });
    }
    return fixturesPromise;
  }

  function showBubble(role, text, className) {
    const node = document.createElement("div");
    node.className = "bubble " + (className || ("bubble-" + role));
    node.textContent = text;
    elements.messages.appendChild(node);
    elements.messages.scrollTop = elements.messages.scrollHeight;
  }

  function showStatus(title, detail, kind) {
    const node = document.createElement("div");
    node.className = "status-box status-" + kind;
    const strong = document.createElement("strong");
    strong.textContent = title;
    const body = document.createElement("div");
    body.textContent = detail;
    node.append(strong, body);
    elements.messages.appendChild(node);
    elements.messages.scrollTop = elements.messages.scrollHeight;
  }

  function clearResult() {
    elements.recommendations.replaceChildren();
    elements.steps.replaceChildren();
    elements.voucherCard.replaceChildren();
    elements.voucherSection.hidden = true;
  }

  function renderMeta() {
    const mode = isMock() ? "演示数据" : "实时接口";
    const conversation = state.conversationId ? " · 会话 " + state.conversationId : " · 尚无会话";
    elements.meta.textContent = mode + " · " + state.endpoint + conversation;
  }

  function setBusy(busy) {
    elements.send.disabled = busy;
    elements.send.textContent = busy ? "请求中…" : "发送";
    elements.endpoint.disabled = busy;
    elements.mockSelect.disabled = busy;
    elements.newConversation.disabled = busy;
  }

  function applyMode() {
    elements.modeBadge.textContent = isMock() ? "演示数据 · mock" : "实时接口";
    elements.modeBadge.className = "badge " + (isMock() ? "badge-mock" : "badge-live");
    elements.mockControl.hidden = !isMock();
    elements.tokenArea.hidden = isMock();
    if (isMock() && Array.from(elements.mockSelect.options).some(function (o) {
      return o.value === state.mockScenario;
    })) {
      elements.mockSelect.value = state.mockScenario;
    }
    renderMeta();
  }

  function mockSend(message) {
    return loadFixtures().then(function (fixtures) {
      if (state.mockScenario === "timeout") {
        return new Promise(function (_, reject) {
          setTimeout(function () {
            const error = new Error("mock timeout");
            error.name = "TimeoutError";
            reject(error);
          }, 500);
        });
      }
      const name = state.mockScenario === "rule-coupon" ? "rule-coupon" : state.mockScenario;
      const fixture = fixtures[name];
      if (name === "rule-coupon") state.endpoint = "/agent/shop";
      if (!fixture) {
        const error = new Error("响应协议错误：未知演示场景 " + name);
        error.name = "ProtocolError";
        return Promise.reject(error);
      }
      if (fixture.body.success !== undefined) return core.normalizeRuleResponse(fixture.body);
      return core.normalizeChatResponse(fixture.body);
    });
  }

  function sendLive(message) {
    if (state.endpoint === "/agent/shop") return liveClient.sendRule(message);
    return liveClient.sendChat(message, state.conversationId);
  }

  function renderShell() {
    renderMeta();
    if (state.phase === core.PHASE.SUCCESS || state.phase === core.PHASE.EMPTY) {
      showBubble("agent", state.answer || "没有返回回答。");
      return;
    }
    if (state.phase === core.PHASE.DEGRADED) {
      showStatus("降级结果 · " + (state.errorCode || "DEGRADED"), state.answer, "warning");
      return;
    }
    if (state.phase === core.PHASE.INVALID_REQUEST) {
      showStatus("请求参数有误", state.answer || state.errorMessage, "error");
      return;
    }
    if (state.phase === core.PHASE.TOOL_ERROR) {
      showStatus("工具调用失败 · " + state.errorCode, state.answer, "error");
      return;
    }
    if (state.phase === core.PHASE.AUTH_REQUIRED) {
      showStatus("尚未登录", state.errorMessage, "error");
      return;
    }
    showStatus("请求未完成", state.errorMessage || state.answer || "请稍后重试。", "error");
  }

  function sendMessage() {
    const message = elements.input.value;
    if (!message.trim()) {
      showStatus("请输入内容", "消息不能为空。", "error");
      return;
    }
    elements.messages.replaceChildren();
    showBubble("user", message.trim());
    state = core.startSending(state, message.trim());
    clearResult();
    showStatus("正在生成推荐", "正在等待 Agent 返回；本页面同时只发送一个请求。", "ok");
    setBusy(true);
    const request = isMock() ? mockSend(message) : sendLive(message);
    request.then(function (response) {
      state = core.applyResponse(state, response);
    }).catch(function (error) {
      state = core.applyFailure(state, error && error.failure
        ? error.failure : core.failureForException(error));
    }).finally(function () {
      setBusy(false);
      renderShell();
      renderer.renderEvidence(state, elements);
    });
  }

  elements.form.addEventListener("submit", function (event) {
    event.preventDefault();
    sendMessage();
  });
  elements.endpoint.addEventListener("change", function () {
    state.endpoint = elements.endpoint.value;
    if (isMock()) {
      state.mockScenario = state.endpoint === "/agent/shop" ? "rule-coupon" : "success";
      elements.mockSelect.value = state.mockScenario;
    }
    if (!isMock()) {
      const typed = elements.input.value;
      state = core.createInitialState(state.endpoint, null);
      state.submittedMessage = typed;
    }
    renderMeta();
  });
  elements.mockSelect.addEventListener("change", function () {
    state.mockScenario = elements.mockSelect.value;
    state.endpoint = state.mockScenario === "rule-coupon" ? "/agent/shop" : "/agent/shop/chat";
    elements.endpoint.value = state.endpoint;
    renderMeta();
  });
  elements.newConversation.addEventListener("click", function () {
    state = core.createInitialState(elements.endpoint.value, isMock()
      ? (elements.endpoint.value === "/agent/shop" ? "rule-coupon" : "success") : null);
    elements.messages.replaceChildren();
    const welcome = document.createElement("p");
    welcome.className = "welcome";
    welcome.textContent = "已开始新会话。";
    elements.messages.appendChild(welcome);
    clearResult();
    elements.input.value = "";
    applyMode();
  });

  applyMode();
})();
