(function (root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.CityHubAgentCore = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function () {
  "use strict";

  const PHASE = Object.freeze({
    IDLE: "idle",
    SENDING: "sending",
    SUCCESS: "success",
    EMPTY: "empty",
    DEGRADED: "degraded",
    AUTH_REQUIRED: "auth-required",
    INVALID_REQUEST: "invalid-request",
    TOOL_ERROR: "tool-error",
    TIMEOUT: "timeout",
    NETWORK_ERROR: "network-error",
    PROTOCOL_ERROR: "protocol-error",
    SERVER_ERROR: "server-error"
  });

  const ERROR_CODES = Object.freeze({
    UNAUTHORIZED: "UNAUTHORIZED",
    INVALID_REQUEST: "INVALID_REQUEST",
    AGENT_NOT_CONFIGURED: "AGENT_NOT_CONFIGURED",
    TIMEOUT: "TIMEOUT",
    NETWORK_ERROR: "NETWORK_ERROR",
    PROTOCOL_ERROR: "PROTOCOL_ERROR"
  });

  function createInitialState(endpoint, mockScenario) {
    return {
      phase: PHASE.IDLE,
      endpoint: endpoint || "/agent/shop/chat",
      mockScenario: mockScenario || null,
      conversationId: null,
      answer: "",
      recommendations: [],
      steps: [],
      voucher: null,
      degraded: false,
      errorCode: null,
      errorMessage: "",
      submittedMessage: ""
    };
  }

  function startSending(state, message) {
    return Object.assign({}, state, {
      phase: PHASE.SENDING,
      submittedMessage: message,
      answer: "",
      recommendations: [],
      steps: [],
      voucher: null,
      degraded: false,
      errorCode: null,
      errorMessage: ""
    });
  }

  function normalizeRecommendation(value) {
    if (!value || typeof value !== "object") throw protocol("recommendation 不是对象");
    if (value.id === undefined || value.id === null) throw protocol("recommendation.id 缺失");
    if (typeof value.name !== "string") throw protocol("recommendation.name 缺失");
    if (typeof value.avgPrice !== "number" || !Number.isInteger(value.avgPrice)) {
      throw protocol("recommendation.avgPrice 必须是整数元");
    }
    return {
      id: String(value.id),
      name: value.name,
      address: typeof value.address === "string" ? value.address : "",
      avgPrice: value.avgPrice,
      score: typeof value.score === "number" ? value.score : null,
      openHours: typeof value.openHours === "string" ? value.openHours : ""
    };
  }

  function normalizeStep(value) {
    if (!value || typeof value !== "object" || typeof value.tool !== "string") {
      throw protocol("ToolTraceItem 缺少 tool");
    }
    return {
      tool: value.tool,
      status: typeof value.status === "string" ? value.status : "unknown",
      detail: typeof value.detail === "string" ? value.detail : ""
    };
  }

  function normalizeChatResponse(body) {
    if (!body || typeof body !== "object" || Array.isArray(body)) throw protocol("响应不是 JSON 对象");
    if (typeof body.answer !== "string") throw protocol("answer 缺失");
    if (!Array.isArray(body.recommendations)) throw protocol("recommendations 必须是数组");
    if (!Array.isArray(body.steps)) throw protocol("steps 必须是数组");
    return {
      conversationId: typeof body.conversationId === "string" && body.conversationId
        ? body.conversationId : null,
      answer: body.answer,
      recommendations: body.recommendations.map(normalizeRecommendation),
      steps: body.steps.map(normalizeStep),
      voucher: null,
      degraded: body.degraded === true,
      errorCode: typeof body.errorCode === "string" && body.errorCode ? body.errorCode : null
    };
  }

  function normalizeRuleResponse(body) {
    if (!body || typeof body !== "object" || typeof body.success !== "boolean") {
      throw protocol("规则接口响应缺少 success");
    }
    if (!body.success) {
      throw protocol(typeof body.errorMsg === "string" ? body.errorMsg : "规则助手返回失败");
    }
    const data = body.data;
    if (!data || typeof data !== "object" || typeof data.answer !== "string") {
      throw protocol("规则接口 data.answer 缺失");
    }
    const recommendations = data.shop ? [normalizeRecommendation(data.shop)] : [];
    const steps = Array.isArray(data.steps)
      ? data.steps.map(function (step) {
        return { tool: String(step), status: "completed", detail: "规则型步骤" };
      }) : [];
    return {
      conversationId: null,
      answer: data.answer,
      recommendations: recommendations,
      steps: steps,
      voucher: data.voucher ? normalizeVoucher(data.voucher) : null,
      degraded: false,
      errorCode: null
    };
  }

  function normalizeVoucher(value) {
    if (!value || typeof value !== "object") throw protocol("voucher 不是对象");
    ["payValue", "actualValue", "saving"].forEach(function (field) {
      if (typeof value[field] !== "number" || !Number.isInteger(value[field])) {
        throw protocol("voucher." + field + " 必须是整数分");
      }
    });
    return {
      id: value.id === undefined || value.id === null ? null : String(value.id),
      shopId: value.shopId === undefined || value.shopId === null ? null : String(value.shopId),
      title: typeof value.title === "string" ? value.title : "未命名优惠券",
      subTitle: typeof value.subTitle === "string" ? value.subTitle : "",
      rules: typeof value.rules === "string" ? value.rules : "",
      payValue: value.payValue,
      actualValue: value.actualValue,
      saving: value.saving,
      stock: typeof value.stock === "number" ? value.stock : null
    };
  }

  function phaseForResponse(response) {
    if (response.errorCode === ERROR_CODES.INVALID_REQUEST) return PHASE.INVALID_REQUEST;
    if (/FAILED$|^PRICE_OVERFLOW$/.test(response.errorCode || "")) return PHASE.TOOL_ERROR;
    if (response.degraded) return PHASE.DEGRADED;
    if (!response.answer.trim()) return PHASE.EMPTY;
    if (response.recommendations.length === 0 && !response.voucher) return PHASE.EMPTY;
    return PHASE.SUCCESS;
  }

  function applyResponse(state, response) {
    const conversationId = state.endpoint === "/agent/shop/chat"
      ? (response.conversationId || state.conversationId) : null;
    return Object.assign({}, state, response, {
      phase: phaseForResponse(response),
      conversationId: conversationId
    });
  }

  function applyFailure(state, failure) {
    return Object.assign({}, state, {
      phase: failure.phase,
      conversationId: state.conversationId,
      errorCode: failure.errorCode || null,
      errorMessage: failure.message || "请求失败",
      answer: "",
      recommendations: [],
      steps: [],
      voucher: null,
      degraded: false
    });
  }

  function failureFromHttp(status, body) {
    const code = body && typeof body.errorCode === "string" ? body.errorCode : null;
    const message = body && typeof body.message === "string" ? body.message
      : body && typeof body.errorMsg === "string" ? body.errorMsg : "";
    if (status === 401) {
      return { phase: PHASE.AUTH_REQUIRED, errorCode: ERROR_CODES.UNAUTHORIZED,
        message: "登录状态缺失或已失效，请填写有效登录 token 后重试。" };
    }
    if (status === 400) {
      return { phase: PHASE.INVALID_REQUEST, errorCode: code || ERROR_CODES.INVALID_REQUEST,
        message: message || "请求参数不正确。" };
    }
    if (status >= 500) {
      return { phase: PHASE.SERVER_ERROR, errorCode: code,
        message: message || "Agent 服务暂时不可用，请稍后重试。" };
    }
    return { phase: PHASE.PROTOCOL_ERROR, errorCode: code || ERROR_CODES.PROTOCOL_ERROR,
      message: message || "接口返回了未预期的状态码 " + status + "。" };
  }

  function failureForException(error) {
    if (error && error.name === "TimeoutError") {
      return { phase: PHASE.TIMEOUT, errorCode: ERROR_CODES.TIMEOUT,
        message: "请求超时，输入内容已保留，可以稍后重试。" };
    }
    if (error && error.name === "ProtocolError") {
      return { phase: PHASE.PROTOCOL_ERROR, errorCode: ERROR_CODES.PROTOCOL_ERROR,
        message: error.message };
    }
    return { phase: PHASE.NETWORK_ERROR, errorCode: ERROR_CODES.NETWORK_ERROR,
      message: "无法连接 Agent 服务，请检查网络和服务状态后重试。" };
  }

  function protocol(message) {
    const error = new Error("响应协议错误：" + message);
    error.name = "ProtocolError";
    return error;
  }

  function formatYuan(value) {
    return Number.isFinite(value) ? "¥" + value + "/人" : "价格未知";
  }

  function formatFen(value) {
    if (!Number.isFinite(value)) return "金额未知";
    return "¥" + (value / 100).toFixed(2);
  }

  function formatScore(value) {
    return Number.isFinite(value) ? (value / 10).toFixed(1) + " 分" : "暂无评分";
  }

  function generateConversationId() {
    if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
      return "chat-" + crypto.randomUUID();
    }
    return "chat-" + Date.now() + "-" + Math.random().toString(16).slice(2, 10);
  }

  return Object.freeze({
    PHASE: PHASE,
    ERROR_CODES: ERROR_CODES,
    createInitialState: createInitialState,
    startSending: startSending,
    normalizeChatResponse: normalizeChatResponse,
    normalizeRuleResponse: normalizeRuleResponse,
    phaseForResponse: phaseForResponse,
    applyResponse: applyResponse,
    applyFailure: applyFailure,
    failureFromHttp: failureFromHttp,
    failureForException: failureForException,
    formatYuan: formatYuan,
    formatFen: formatFen,
    formatScore: formatScore,
    generateConversationId: generateConversationId
  });
});
