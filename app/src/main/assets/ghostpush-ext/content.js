(() => {
  // Inject page-hook.js into main JS world so we can inspect window.AppModel and wrap fetch
  const script = document.createElement("script");
  script.src = browser.runtime.getURL("page-hook.js");
  script.onload = () => script.remove();
  (document.head || document.documentElement).appendChild(script);

  const pending = new Map();

  window.addEventListener("message", (ev) => {
    if (ev.source !== window || ev.origin !== location.origin) return;
    const msg = ev.data;
    if (!msg || !msg.__ghostPush || msg.dir !== "to-ext") return;

    if (msg.type === "status") {
      browser.runtime.sendMessage({ type: "status", payload: msg.payload }).catch(() => {});
      return;
    }
    if (msg.reqId && pending.has(msg.reqId)) {
      const done = pending.get(msg.reqId);
      pending.delete(msg.reqId);
      done({ payload: msg.payload || null, error: msg.error || null });
    }
  });

  browser.runtime.onMessage.addListener((msg) => {
    if (!msg || !msg.cmd) return;
    return new Promise((resolve) => {
      const reqId = String(Date.now()) + "-" + Math.random().toString(36).slice(2);
      pending.set(reqId, resolve);
      window.postMessage({
        __ghostPush: true,
        dir: "to-page",
        type: msg.cmd,
        reqId,
        payload: msg.payload || null
      }, location.origin);
      const timeoutMs = msg.cmd === "submitRow" ? 300000 : 30000;
      setTimeout(() => {
        if (pending.has(reqId)) {
          pending.delete(reqId);
          resolve({
            payload: null,
            error: msg.cmd === "submitRow"
              ? "TIMEOUT_SUBMIT"
              : "หมดเวลารอตอบกลับจากหน้า AppSheet"
          });
        }
      }, timeoutMs);
    });
  });
})();
