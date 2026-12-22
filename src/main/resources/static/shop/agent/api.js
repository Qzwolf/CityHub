(function (root, factory) {
  const core = typeof module === "object" && module.exports ? require("./core.js") : root.CityHubAgentCore;
  const api = factory(core);
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.CityHubAgentApi = api;
})(typeof globalThis !== "undefined" ? globalThis : this, function (core) {
  "use strict";

  function requestError(failure) {
    const error = new Error(failure.message);
    error.name = "AgentRequestError";
    error.failure = failure;
    return error;
  }

  function timeoutError() {
    const error = new Error("request timeout");
    error.name = "TimeoutError";
    return error;
  }

  function protocolError(message) {
    const error = new Error(message);
    error.name = "ProtocolError";
    return error;
  }

  function createClient(options) {
    const config = options || {};
    const fetchImpl = config.fetchImpl || (typeof fetch === "function" ? fetch.bind(globalThis) : null);
    const tokenProvider = config.tokenProvider || function () { return ""; };
    if (!fetchImpl) throw new Error("fetch 不可用");

    async function send(endpoint, message, conversationId) {
      const token = String(tokenProvider() || "").trim();
      if (!token) {
        throw requestError({
          phase: core.PHASE.AUTH_REQUIRED,
          errorCode: core.ERROR_CODES.UNAUTHORIZED,
          message: "请先填写有效的 CityHub 登录 token。"
        });
      }
      const rule = endpoint === "/agent/shop";
      const body = rule ? { message: message } : { message: message };
      if (!rule && conversationId) body.conversationId = conversationId;
      const controller = new AbortController();
      const timeoutMs = config.timeoutMs || (rule ? 10000 : 30000);
      let timedOut = false;
      const timer = setTimeout(function () {
        timedOut = true;
        controller.abort();
      }, timeoutMs);
      try {
        const response = await fetchImpl(endpoint, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "authorization": token
          },
          body: JSON.stringify(body),
          signal: controller.signal
        });
        let parsed = null;
        let parseFailed = false;
        try {
          parsed = await response.json();
        } catch (ignored) {
          parseFailed = true;
        }
        if (!response.ok) {
          throw requestError(core.failureFromHttp(response.status, parseFailed ? null : parsed));
        }
        if (parseFailed) throw protocolError("响应协议错误：服务端没有返回有效 JSON");
        return rule ? core.normalizeRuleResponse(parsed) : core.normalizeChatResponse(parsed);
      } catch (error) {
        if (error && error.name === "AgentRequestError") throw error;
        if (timedOut || error && error.name === "TimeoutError") {
          throw requestError(core.failureForException(timeoutError()));
        }
        if (error && error.name === "ProtocolError") {
          throw requestError(core.failureForException(error));
        }
        if (error && error.name === "AbortError") {
          throw requestError(core.failureForException(timeoutError()));
        }
        throw requestError(core.failureForException(error));
      } finally {
        clearTimeout(timer);
      }
    }

    return Object.freeze({
      sendChat: function (message, conversationId) {
        return send("/agent/shop/chat", message, conversationId);
      },
      sendRule: function (message) {
        return send("/agent/shop", message, null);
      },
      send: send
    });
  }

  return Object.freeze({ createClient: createClient });
});
