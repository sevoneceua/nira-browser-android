// Relays the extracted result from the content script to the app (native messaging port).
let port = null;

function connect() {
  try {
    port = browser.runtime.connectNative("niraex.check");
    port.onDisconnect.addListener(() => { port = null; });
  } catch (e) {
    port = null;
  }
}
connect();

browser.runtime.onMessage.addListener((msg) => {
  if (!msg || msg.type !== "niraex.check.result") return;
  if (!port) connect();
  if (port) port.postMessage(msg);
});
