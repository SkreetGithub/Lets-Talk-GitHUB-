// The only page of the extension that other sites may open. Links in our emails and the Google / company sign-in
// end here. It passes on the one-time code and nothing else. The code is worthless without the secret that this
// browser saved when the person asked for the link, so a link made by somebody else does nothing.
const from = new URLSearchParams(location.search), to = new URLSearchParams();
for (const k of ["code", "error", "error_code", "error_description"]) { const v = from.get(k); if (v) to.set(k, v.slice(0, 500)); }
location.replace("/panel.html" + (to.size ? "?" + to : ""));
