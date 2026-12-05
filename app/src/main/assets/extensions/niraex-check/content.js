// Runs on browserscan.net. The scan fills the page progressively, so poll until the sections we
// need are present and the extracted data stops changing, then send it once.
(function () {
  let last = "";
  let stable = 0;
  let tries = 0;
  let sent = false;

  const timer = setInterval(() => {
    tries++;
    if (sent || tries > 80) { clearInterval(timer); return; }
    let r;
    try { r = bsExtract(document); } catch (e) { return; }
    const s = r.summary || {};
    const sec = r.sections || {};
    const ready = s.ip && s.authenticity && sec["Software"] && sec["Hardware"] && sec["IP address"];
    if (!ready) return;
    const json = JSON.stringify(r);
    if (json === last) stable++; else { stable = 0; last = json; }
    if (stable >= 2) {
      sent = true;
      clearInterval(timer);
      browser.runtime.sendMessage({ type: "niraex.check.result", result: r, url: location.href });
    }
  }, 1500);
})();
