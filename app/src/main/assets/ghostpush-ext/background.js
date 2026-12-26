const port = browser.runtime.connectNative("ghostpush");

function findAppSheetTab() {
  return browser.tabs.query({}).then((tabs) => {
    if (!Array.isArray(tabs) || tabs.length === 0) return null;
    const appTabs = tabs.filter((t) => t && t.url && t.url.includes("appsheet.com/start/"));
    // Prefer active AppSheet tab, or the most recently opened AppSheet tab (avoids stale zombie tabs)
    const activeApp = appTabs.find((t) => t.active);
    if (activeApp) return activeApp;
    if (appTabs.length > 0) return appTabs[appTabs.length - 1];
    return tabs.find((t) => t && t.active) || tabs[tabs.length - 1] || null;
  });
}

// Forward status beacons from content script -> native Kotlin
browser.runtime.onMessage.addListener((msg) => {
  if (msg && msg.type === "status") {
    try {
      port.postMessage({ type: "status", payload: msg.payload });
    } catch (_) {}
  }
});

// Handle commands from native Kotlin -> content script -> page-hook.js
port.onMessage.addListener(async (msg) => {
  if (!msg || !msg.reqId) return;
  try {
    const tab = await findAppSheetTab();
    if (!tab || !tab.id) {
      port.postMessage({ reqId: msg.reqId, error: "ไม่พบแท็บ AppSheet ที่เปิดอยู่" });
      return;
    }
    const resp = await browser.tabs.sendMessage(tab.id, {
      cmd: msg.cmd,
      payload: msg.payload || null
    });
    port.postMessage({
      reqId: msg.reqId,
      payload: resp ? resp.payload : null,
      error: resp ? resp.error : null
    });
  } catch (e) {
    port.postMessage({ reqId: msg.reqId, error: String(e && e.message ? e.message : e) });
  }
});
