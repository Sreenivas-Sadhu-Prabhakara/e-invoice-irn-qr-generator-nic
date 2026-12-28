/* e-Invoice IRN + QR Generator: the local interface.
 *
 * Every rule lives in the Java domain behind /api; this file only collects input and draws the answers.
 * All user text goes in with textContent, never as markup. */
(function () {
  "use strict";

  var S = null;          // /api/state
  var pageToday = null;  // the date the page showed when it was loaded
  var openDoc = 0;
  var timer = 0;
  var lastSuggestion = "";

  function byId(id) { return document.getElementById(id); }
  function el(tag, cls, text) {
    var n = document.createElement(tag);
    if (tag === "input") n.type = "text";
    if (cls) n.className = cls;
    if (text !== undefined && text !== null) n.textContent = String(text);
    return n;
  }
  function clear(n) { while (n.firstChild) n.removeChild(n.firstChild); }
  function option(value, label) { var o = el("option", "", label); o.value = value; return o; }
  function button(text, cls, onClick) { var b = el("button", cls || "btn ghost", text); b.type = "button"; b.addEventListener("click", onClick); return b; }
  function chip(text, colour) { return el("span", "chip " + colour, text); }
  function labelled(labelText, control) {
    var f = el("div", "field");
    var l = el("label", "", labelText);
    l.htmlFor = control.id;
    f.appendChild(l); f.appendChild(control);
    return f;
  }

  function flash(msg, level) {
    var box = byId("flash");
    box.textContent = msg || "";
    if (level) box.setAttribute("data-level", level); else box.removeAttribute("data-level");
    box.hidden = !msg;
    if (msg) box.scrollIntoView({ block: "nearest" });
  }
  function fail(e) { flash(e.message, "bad"); }

  function api(method, path, body) {
    var opts = { method: method, headers: {} };
    if (body !== undefined) { opts.headers["Content-Type"] = "application/json"; opts.body = JSON.stringify(body); }
    return fetch(path, opts).then(function (r) {
      return r.json().then(function (j) {
        if (!r.ok) throw new Error(j && j.error ? j.error : "the tool answered " + r.status);
        return j;
      });
    });
  }

  /* A table that becomes labelled cards on a phone: each cell carries its column name. */
  function table(head, rows, numeric) {
    var wrap = el("div", "tablewrap stack");
    wrap.tabIndex = 0;
    var t = el("table", "board");
    var tr = el("tr");
    head.forEach(function (h) { tr.appendChild(el("th", "", h)); });
    var thead = el("thead"); thead.appendChild(tr); t.appendChild(thead);
    var tb = el("tbody");
    rows.forEach(function (r) {
      var row = el("tr");
      r.forEach(function (c, i) {
        var td = el("td", numeric && numeric.indexOf(i) >= 0 ? "num" : "");
        td.setAttribute("data-label", head[i] || "");
        if (c instanceof Node) td.appendChild(c); else td.textContent = c == null ? "" : String(c);
        row.appendChild(td);
      });
      tb.appendChild(row);
    });
    t.appendChild(tb);
    wrap.appendChild(t);
    return wrap;
  }

  var STATUS = {
    IRN: ["IRN recorded", "green"], IRN_NEEDED: ["IRN needed", "red"], IRN_UNKNOWN: ["IRN: cannot tell", "amber"],
    IRN_OPTIONAL: ["IRN optional", "grey"], NO_IRN_NEEDED: ["no IRN needed", "grey"], CANCELLED: ["IRN cancelled", "grey"], VOID: ["void", "grey"]
  };
  function statusChip(s) { var x = STATUS[s] || [s, "grey"]; return chip(x[0], x[1]); }

  var APP = { REQUIRED: ["IRN needed", "need"], OPTIONAL: ["IRN optional", ""], NOT_REQUIRED: ["No IRN needed", ""], UNKNOWN: ["Cannot tell yet", "unknown"] };
  function appBox(a) {
    var x = APP[a.status] || [a.status, ""];
    var box = el("div", "irnbox " + x[1]);
    box.appendChild(el("strong", "", x[0]));
    box.appendChild(el("p", "", a.reason));
    return box;
  }

  /* ---------- tabs ---------- */

  var tabs = Array.prototype.slice.call(document.querySelectorAll("[data-tab]"));
  function show(name) {
    tabs.forEach(function (b) {
      var on = b.getAttribute("data-tab") === name;
      b.setAttribute("aria-pressed", on ? "true" : "false");
      byId("panel-" + b.getAttribute("data-tab")).hidden = !on;
    });
    flash("");
  }
  tabs.forEach(function (b) { b.addEventListener("click", function () { show(b.getAttribute("data-tab")); }); });

  /* ---------- state ---------- */

  function load() {
    return api("GET", "/api/state").then(function (s) {
      var oldToday = S ? S.today : null;
      S = s;
      if (!pageToday) pageToday = s.today;
      byId("data-file").textContent = s.dataFile;
      // "today" is taken when the form is filled, not when the page was first opened
      if (!byId("f-date").value || byId("f-date").value === oldToday) byId("f-date").value = s.today;
      setup();
      fillStatic();
      fillPartyPick();
      drawRegister();
      fillSettings();
      suggest();
      preview();
      if (openDoc) showDoc(openDoc);
    });
  }

  function setup() {
    var box = byId("setup");
    var miss = [];
    if (!S.settings.complete) miss.push("your business details");
    if (S.settings.highestTurnover === "") miss.push("your highest turnover (without it the tool cannot say whether an IRN is needed)");
    box.hidden = miss.length === 0;
    box.textContent = miss.length ? "Under Settings, enter " + miss.join(" and ") + "." : "";
  }

  var staticDone = false;
  function stateOptions(sel, first) {
    clear(sel);
    sel.appendChild(option("", first));
    S.states.forEach(function (st) { sel.appendChild(option(String(st.code), st.name + " (" + String(st.code).padStart(2, "0") + ")")); });
  }
  function fillStatic() {
    if (staticDone) return;
    staticDone = true;
    stateOptions(byId("f-pos"), "Default");
    stateOptions(byId("p-state"), "Choose the state");
    stateOptions(byId("s-state"), "From the GSTIN");
    addLine();
  }

  function kind() { return document.querySelector("input[name=kind]:checked").value; }
  function docType() { return kind() === "B2B" ? byId("f-doctype").value : "INV"; }
  function series() { return kind() === "B2B" ? byId("f-doctype").value : "SELF"; }

  /* ---------- the form ---------- */

  var PARTY = ["gstin", "legalName", "tradeName", "addr1", "addr2", "loc", "pin"];
  var SHIP = ["gstin", "legalName", "addr1", "loc", "pin"];

  function arrangeKind() {
    var k = kind();
    var self = k !== "B2B";
    byId("f-doctype-wrap").hidden = self;
    byId("f-ref").hidden = self || byId("f-doctype").value === "INV";
    byId("p-head").textContent = self ? (k === "RCMIMP" ? "Supplier outside India" : "Unregistered supplier") : "Buyer";
    byId("p-gstin-wrap").hidden = self;
    byId("p-state-wrap").hidden = k !== "RCMDOM";
    byId("p-country-wrap").hidden = k !== "RCMIMP";
    byId("p-pin-wrap").hidden = k === "RCMIMP";
    byId("pos-hint").textContent = self ? "default: your own state" : "default: the buyer's state";
    fillPartyPick();
  }

  /* A change of kind changes who the party is: clear what was typed for the other kind. */
  function onKind() {
    PARTY.forEach(function (f) { byId("p-" + f).value = ""; });
    byId("p-state").value = ""; byId("p-country").value = ""; byId("f-pos").value = "";
    if (kind() === "RCMIMP") Array.prototype.forEach.call(document.querySelectorAll(".line select.svc"), function (s) { s.value = "Y"; });
    arrangeKind();
    suggest(true);
    preview();
  }
  Array.prototype.forEach.call(document.querySelectorAll("input[name=kind]"), function (r) { r.addEventListener("change", onKind); });
  byId("f-doctype").addEventListener("change", function () { arrangeKind(); suggest(true); preview(); });
  byId("f-date").addEventListener("change", function () { suggest(); });

  function fillPartyPick() {
    if (!S) return;
    var sel = byId("p-pick");
    clear(sel);
    sel.appendChild(option("", "Choose a party used before"));
    var k = kind(), n = 0;
    S.parties.forEach(function (p, i) {
      if (p.supplyType !== k) return;
      n++;
      sel.appendChild(option(String(i), p.legalName + (p.gstin ? " · " + p.gstin : "")));
    });
    byId("p-pick-wrap").hidden = n === 0;
  }
  byId("p-pick").addEventListener("change", function () {
    var p = S.parties[Number(this.value)];
    if (!p || this.value === "") return;
    PARTY.forEach(function (f) { byId("p-" + f).value = p[f] || ""; });
    byId("p-state").value = p.state ? String(p.state) : "";
    byId("p-country").value = p.country || "";
    preview();
  });

  /* Suggest the next number unless the user has typed their own. */
  function suggest(force) {
    if (!S) return;
    var cur = byId("f-number").value.trim();
    if (!force && cur && cur !== lastSuggestion) return;
    api("GET", "/api/suggest?series=" + series() + "&date=" + encodeURIComponent(byId("f-date").value)).then(function (r) {
      var now = byId("f-number").value.trim();
      if (force || !now || now === lastSuggestion) { byId("f-number").value = r.number; preview(); }
      lastSuggestion = r.number;
    }).catch(function () { /* a half-typed date: the preview names it */ });
  }

  function addLine() {
    var box = el("div", "line");
    var n = byId("lines").children.length + 1;
    var id = "l" + Date.now().toString(36) + n;
    function input(name, ph, mode) { var i = el("input"); i.id = id + "-" + name; i.className = name; if (ph) i.placeholder = ph; if (mode) i.inputMode = mode; return i; }
    var desc = input("desc", "e.g. Carbide end mill 10 mm");
    var svc = el("select", "svc"); svc.id = id + "-svc";
    svc.appendChild(option("N", "Goods (HSN)")); svc.appendChild(option("Y", "Service (SAC)"));
    if (kind() === "RCMIMP") svc.value = "Y";
    var hsn = input("hsn", "e.g. 82077010", "numeric");
    var qty = input("qty", "e.g. 10", "decimal");
    var unit = el("select", "unit"); unit.id = id + "-unit";
    unit.appendChild(option("", "None (services)"));
    S.units.forEach(function (u) { unit.appendChild(option(u, u)); });
    unit.value = "NOS";
    var price = input("price", "e.g. 1,234.50", "decimal");
    var disc = input("disc", "0", "decimal");
    var rate = el("select", "rate"); rate.id = id + "-rate";
    rate.appendChild(option("", "Choose"));
    S.rates.forEach(function (r) { rate.appendChild(option(r, r + "%")); });
    var grid = el("div", "row3");
    grid.appendChild(labelled("Description", desc));
    grid.appendChild(labelled("Goods or service", svc));
    grid.appendChild(labelled("HSN or SAC (4, 6 or 8 digits)", hsn));
    grid.appendChild(labelled("Quantity", qty));
    grid.appendChild(labelled("Unit", unit));
    grid.appendChild(labelled("Price per unit (Rs)", price));
    grid.appendChild(labelled("Discount on the line (Rs)", disc));
    grid.appendChild(labelled("GST rate", rate));
    box.appendChild(el("h4", "", "Line " + n));
    box.appendChild(grid);
    // the unit belongs to the goods: switching to a service clears it, and back to goods asks again
    svc.addEventListener("change", function () { unit.value = svc.value === "Y" ? "" : "NOS"; });
    box.appendChild(button("Remove this line", "btn ghost small", function () {
      box.parentNode.removeChild(box);
      Array.prototype.forEach.call(byId("lines").children, function (c, i) { c.querySelector("h4").textContent = "Line " + (i + 1); });
      preview();
    }));
    byId("lines").appendChild(box);
  }
  byId("add-line").addEventListener("click", function () { addLine(); preview(); });

  function partyBody(prefix, fields) {
    var p = {};
    fields.forEach(function (f) { p[f] = byId(prefix + f).value; });
    return p;
  }

  function body() {
    var k = kind();
    var party = partyBody("p-", PARTY);
    if (k !== "B2B") party.gstin = "";
    party.state = k === "RCMDOM" ? byId("p-state").value : "";
    var ship = partyBody("s-", SHIP);
    ship.state = byId("s-state").value;
    var anyShip = SHIP.some(function (f) { return ship[f].trim() !== ""; });
    var lines = [];
    Array.prototype.forEach.call(byId("lines").children, function (c) {
      lines.push({
        description: c.querySelector(".desc").value, service: c.querySelector(".svc").value, hsn: c.querySelector(".hsn").value,
        qty: c.querySelector(".qty").value, unit: c.querySelector(".unit").value, price: c.querySelector(".price").value,
        discount: c.querySelector(".disc").value, rate: c.querySelector(".rate").value
      });
    });
    return {
      supplyType: k, docType: docType(), number: byId("f-number").value, date: byId("f-date").value, pageToday: pageToday,
      party: party, pos: byId("f-pos").value, shipTo: anyShip ? ship : null, country: k === "RCMIMP" ? byId("p-country").value : "",
      refNumber: byId("f-refnumber").value, refDate: byId("f-refdate").value, note: byId("f-note").value, lines: lines
    };
  }

  function findings(issues) {
    var ul = el("ul", "findings");
    issues.forEach(function (i) {
      var li = el("li", i.level === "error" ? "bad" : "warn");
      li.appendChild(el("strong", "", i.level === "error" ? "Must fix" : "Check"));
      li.appendChild(document.createTextNode(i.text));
      ul.appendChild(li);
    });
    return ul;
  }

  function linesTable(lines, intra) {
    return table(["Description", "HSN/SAC", "Qty", "Price (Rs)", "Discount (Rs)", "Taxable (Rs)", "GST", intra ? "CGST + SGST (Rs)" : "IGST (Rs)", "Total (Rs)"],
      lines.map(function (l) {
        return [l.description, l.hsn, l.qty + (l.unit ? " " + l.unit : ""), l.price, l.discount, l.taxable, l.rate + "%",
          intra ? l.cgst + " + " + l.sgst : l.igst, l.total];
      }), [2, 3, 4, 5, 6, 7, 8]);
  }

  function totalsBlock(t, intra) {
    var d = el("div", "totals");
    d.appendChild(el("p", "", "Taxable value: Rs " + t.taxable));
    d.appendChild(el("p", "", intra ? "CGST: Rs " + t.cgst + " · SGST: Rs " + t.sgst : "IGST: Rs " + t.igst));
    d.appendChild(el("p", "total", "Total: Rs " + t.total));
    return d;
  }

  function preview() {
    clearTimeout(timer);
    timer = setTimeout(function () {
      var box = byId("preview");
      api("POST", "/api/preview", body()).then(function (c) {
        clear(box);
        box.appendChild(appBox(c.applicability));
        if (c.issues.length) box.appendChild(findings(c.issues));
        if (c.lines.length) {
          box.appendChild(el("p", "hint", c.intra ? "Intra-state: CGST and SGST, each half the rate, rounded half up to the paisa on each line."
            : "Inter-state: IGST, rounded half up to the paisa on each line."));
          box.appendChild(linesTable(c.lines, c.intra));
          box.appendChild(totalsBlock(c.totals, c.intra));
        }
        byId("issue").disabled = !c.ok;
      }).catch(function (e) {
        clear(box);
        box.appendChild(findings([{ level: "error", text: e.message }]));
        byId("issue").disabled = true;
      });
    }, 250);
  }
  byId("doc-form").addEventListener("input", preview);
  byId("doc-form").addEventListener("change", preview);

  byId("doc-form").addEventListener("submit", function (e) {
    e.preventDefault();
    api("POST", "/api/issue", body()).then(function (d) {
      flash(d.kind + " " + d.number + " issued. " + (d.status === "IRN_NEEDED" ? "It is not valid until its IRN is recorded: open it below." : ""), "ok");
      byId("f-number").value = ""; lastSuggestion = "";
      openDoc = d.id;
      return load().then(function () { show("register"); flash(d.kind + " " + d.number + " issued.", "ok"); });
    }).catch(fail);
  });

  /* ---------- register ---------- */

  function drawRegister() {
    var box = byId("register");
    clear(box);
    if (!S.docs.length) { box.appendChild(el("p", "empty", "Nothing issued yet.")); return; }
    box.appendChild(table(["Number", "Date", "Kind", "Party", "Total (Rs)", "Status", ""], S.docs.map(function (d) {
      return [d.number, d.date, d.kind + (d.refNumber ? " against " + d.refNumber : ""), d.party + " · " + d.partyGstin, d.total,
        statusChip(d.status), button("Open", "btn ghost small", function () { showDoc(d.id); })];
    }), [4]));
  }

  function showDoc(id) {
    api("GET", "/api/doc?id=" + id).then(function (d) {
      openDoc = id;
      byId("doc-panel").hidden = false;
      byId("doc-title").textContent = d.kind + " " + d.number + " · " + d.date;
      var b = byId("doc-body");
      clear(b);
      var chipRow = el("p"); chipRow.appendChild(statusChip(d.status)); b.appendChild(chipRow);
      if (d.banner) b.appendChild(el("p", "flash bad", d.banner));
      if (d.irn && d.irn.irn) b.appendChild(el("p", "hint", "Why it needed an IRN: " + d.applicability.reason));
      else b.appendChild(appBox(d.applicability));
      if (d.window && d.window.text) b.appendChild(findings([{ level: d.window.level, text: d.window.text }]));
      b.appendChild(el("p", "", "Supplier: " + d.seller.legalName + " · " + (d.seller.gstin || "no GSTIN") + "   Recipient: " + d.buyer.legalName + " · " + (d.buyer.gstin || "no GSTIN")));
      b.appendChild(el("p", "", "Place of supply: " + d.pos + " · recorded " + d.recordedAt + " IST"));
      b.appendChild(linesTable(d.lines, d.intra));
      b.appendChild(totalsBlock(d.totals, d.intra));

      if (d.irn && d.irn.irn) {
        var ib = el("div", "irnbox");
        ib.appendChild(el("strong", "", "IRN recorded"));
        ib.appendChild(el("p", "mono", d.irn.irn));
        ib.appendChild(el("p", "", "Ack No " + d.irn.ackNo + " · Ack date " + d.irn.ackDt));
        ib.appendChild(el("p", "", d.irn.signatureVerified ? "The QR's signature was checked against the IRP key under Settings."
          : "The QR's signature was not checked (no IRP key under Settings). Its fields match this document."));
        b.appendChild(ib);
      }

      var acts = el("div", "btnrow");
      var pdf = el("a", "btn primary", "Open the PDF"); pdf.href = "/api/pdf?id=" + id; pdf.target = "_blank"; pdf.rel = "noopener";
      acts.appendChild(pdf);
      if (d.irpFile) {
        var f = el("a", "btn ghost", "Download the IRP file (.json)"); f.href = "/api/irp.json?id=" + id;
        acts.appendChild(f);
      }
      b.appendChild(acts);
      if (d.irpFile) b.appendChild(el("p", "hint", S.layoutNotice));

      if (!d.irn.irn && d.status !== "VOID" && d.status !== "CANCELLED" && (d.applicability.status === "REQUIRED" || d.applicability.status === "OPTIONAL")) {
        b.appendChild(el("h4", "", "Record the IRP's reply"));
        b.appendChild(el("p", "hint", "Paste the whole JSON reply the IRP or your GSP gave for this document (with Irn, AckNo, AckDt and SignedQRCode). The tool checks every field the IRP certified in the signed QR against this document and refuses a reply that does not match."));
        var ta = el("textarea"); ta.id = "reply-" + id; ta.rows = 5;
        b.appendChild(labelled("IRP reply (JSON)", ta));
        b.appendChild(button("Check and record", "btn primary", function () {
          api("POST", "/api/irn?id=" + id, { reply: ta.value }).then(function () { flash("IRN recorded on " + d.number + ".", "ok"); return load(); }).catch(fail);
        }));
      }
      if (d.irn.irn && d.status === "IRN") {
        b.appendChild(el("h4", "", "Record a cancellation made on the IRP"));
        b.appendChild(el("p", "hint", "Only inside the IRP's window from the acknowledgement. After that, raise a credit note."));
        var reason = el("select"); reason.id = "cr-" + id;
        reason.appendChild(option("", "Choose a reason"));
        S.cancelReasons.forEach(function (r) { reason.appendChild(option(r.code, r.code + " " + r.label)); });
        var remark = el("input"); remark.id = "cm-" + id;
        b.appendChild(labelled("Reason", reason));
        b.appendChild(labelled("Remark", remark));
        b.appendChild(button("Record the cancellation", "btn ghost", function () {
          api("POST", "/api/cancel?id=" + id, { reason: reason.value, remark: remark.value }).then(function () { flash("Cancellation recorded.", "ok"); return load(); }).catch(fail);
        }));
      }
      if (!d.irn.irn && d.status !== "VOID" && d.status !== "CANCELLED") {
        b.appendChild(el("h4", "", "Void it"));
        b.appendChild(el("p", "hint", "For a document that was never reported to the IRP. Its number stays used. A document that needed no IRN is corrected with a credit note instead."));
        var vr = el("input"); vr.id = "vr-" + id;
        b.appendChild(labelled("Why it is void", vr));
        b.appendChild(button("Void", "btn ghost", function () {
          api("POST", "/api/void?id=" + id, { remark: vr.value }).then(function () { flash(d.number + " voided.", "ok"); return load(); }).catch(fail);
        }));
      }
      if (d.events.length) {
        b.appendChild(el("h4", "", "History"));
        var ul = el("ul");
        d.events.forEach(function (e) { ul.appendChild(el("li", "", e.at + " · " + e.type + (e.reason ? " · " + e.reason : "") + (e.remark ? " · " + e.remark : ""))); });
        b.appendChild(ul);
      }
      byId("doc-panel").scrollIntoView({ block: "nearest" });
    }).catch(fail);
  }

  /* ---------- settings ---------- */

  var settingsDone = false;
  function fillSettings() {
    if (settingsDone) return;
    settingsDone = true;
    var s = S.settings;
    PARTY.forEach(function (f) { byId("b-" + f).value = s[f] || ""; });
    byId("b-highest").value = s.highestTurnover;
    byId("b-aato").value = s.aato;
    byId("b-key").value = s.irpKeyPem;
    var p = S.params;
    byId("x-threshold").value = p.eInvoiceThreshold;
    byId("x-thresholdFrom").value = p.thresholdFrom;
    byId("x-reportingAato").value = p.reportingAato;
    byId("x-reportingDays").value = p.reportingDays;
    byId("x-cancelHours").value = p.cancelHours;
    byId("x-schema12From").value = p.schema12From;
    byId("x-rcmVoluntaryFrom").value = p.rcmVoluntaryFrom;
    byId("x-rcmIrnFrom").value = p.rcmIrnFrom;
  }
  byId("settings-form").addEventListener("submit", function (e) {
    e.preventDefault();
    var b = partyBody("b-", PARTY);
    b.highestTurnover = byId("b-highest").value;
    b.aato = byId("b-aato").value;
    b.irpKeyPem = byId("b-key").value;
    api("PUT", "/api/settings", b).then(function () { flash("Business details saved.", "ok"); return load(); }).catch(fail);
  });
  byId("params-form").addEventListener("submit", function (e) {
    e.preventDefault();
    api("PUT", "/api/params", {
      eInvoiceThreshold: byId("x-threshold").value, thresholdFrom: byId("x-thresholdFrom").value,
      reportingAato: byId("x-reportingAato").value, reportingDays: byId("x-reportingDays").value,
      cancelHours: byId("x-cancelHours").value, schema12From: byId("x-schema12From").value,
      rcmVoluntaryFrom: byId("x-rcmVoluntaryFrom").value, rcmIrnFrom: byId("x-rcmIrnFrom").value
    }).then(function () { flash("Figures saved.", "ok"); return load(); }).catch(fail);
  });

  arrangeKind();
  load().catch(fail);
})();
