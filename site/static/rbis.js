// Dark/light switch (remembered, shared with the other etworks.xyz sites) and copy buttons on code.
(function () {
  var root = document.documentElement;
  var btn = document.querySelector(".theme");
  if (btn) btn.addEventListener("click", function () {
    var dark = root.dataset.theme ? root.dataset.theme === "dark" : !matchMedia("(prefers-color-scheme: light)").matches;
    root.dataset.theme = dark ? "light" : "dark";
    try { localStorage.setItem("edx-theme", root.dataset.theme); } catch (e) {}
  });
  document.querySelectorAll(".code").forEach(function (block) {
    var b = document.createElement("button");
    b.className = "copy";
    b.type = "button";
    b.textContent = "Copy";
    b.addEventListener("click", function () {
      var text = block.querySelector("code").innerText;
      (navigator.clipboard ? navigator.clipboard.writeText(text) : Promise.reject()).then(function () {
        b.textContent = "Copied";
        setTimeout(function () { b.textContent = "Copy"; }, 1400);
      }).catch(function () { b.textContent = "Select and copy"; });
    });
    block.appendChild(b);
  });
})();

// Search: the whole guide, wiki and examples, from search.json (made by build.py). "/" jumps to the box.
(function () {
  var box = document.getElementById("q"), list = document.getElementById("results");
  if (!box || !list) return;
  var index = null, picked = -1, shown = [];
  function load() {
    if (index) return Promise.resolve(index);
    return fetch("search.json").then(function (r) { return r.json(); }).then(function (d) { index = d; return d; });
  }
  function esc(s) { return s.replace(/[&<>"]/g, function (c) { return {"&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;"}[c]; }); }
  function snippet(text, words) {
    var low = text.toLowerCase(), at = -1;
    for (var i = 0; i < words.length && at < 0; i++) at = low.indexOf(words[i]);
    var start = Math.max(0, at - 50), s = (start > 0 ? "…" : "") + text.substr(start, 150) + (text.length > start + 150 ? "…" : "");
    s = esc(s);
    words.forEach(function (w) { if (w.length > 1) s = s.replace(new RegExp("(" + w.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") + ")", "ig"), "<mark>$1</mark>"); });
    return s;
  }
  function score(e, words) {
    var h = e.h.toLowerCase(), x = e.x.toLowerCase(), t = e.t.toLowerCase(), total = 0;
    for (var i = 0; i < words.length; i++) {
      var w = words[i], s = 0;
      if (h.indexOf(w) >= 0) s += h === w ? 30 : 12;
      if (t.indexOf(w) >= 0) s += 3;
      var n = x.split(w).length - 1;
      if (n) s += Math.min(n, 6) + 2;
      if (!s) return 0;           // every word must appear somewhere
      total += s;
    }
    return total;
  }
  function show() {
    var q = box.value.trim().toLowerCase();
    if (q.length < 2) { list.hidden = true; return; }
    load().then(function (d) {
      var words = q.split(/\s+/).filter(Boolean);
      shown = d.map(function (e) { return {e: e, s: score(e, words)}; }).filter(function (r) { return r.s > 0; })
        .sort(function (a, b) { return b.s - a.s; }).slice(0, 8);
      picked = shown.length ? 0 : -1;
      list.innerHTML = shown.length ? shown.map(function (r, i) {
        var e = r.e;
        return '<a href="' + e.p + (e.a ? "#" + e.a : "") + '"' + (i === 0 ? ' class="on"' : "") + '><b>' + esc(e.h) +
          '</b><span class="where">' + esc(e.t) + '</span><span class="snip">' + snippet(e.x, words) + "</span></a>";
      }).join("") : '<p class="none">Nothing found for “' + esc(q) + '”.</p>';
      list.hidden = false;
    });
  }
  function move(by) {
    var links = list.querySelectorAll("a");
    if (!links.length) return;
    picked = (picked + by + links.length) % links.length;
    links.forEach(function (a, i) { a.classList.toggle("on", i === picked); });
    links[picked].scrollIntoView({block: "nearest"});
  }
  box.addEventListener("input", show);
  box.addEventListener("focus", function () { load(); if (box.value) show(); });
  box.addEventListener("keydown", function (ev) {
    if (ev.key === "ArrowDown") { move(1); ev.preventDefault(); }
    else if (ev.key === "ArrowUp") { move(-1); ev.preventDefault(); }
    else if (ev.key === "Enter") { var a = list.querySelectorAll("a")[picked]; if (a) location.href = a.href; }
    else if (ev.key === "Escape") { list.hidden = true; box.blur(); }
  });
  document.addEventListener("click", function (ev) { if (!ev.target.closest(".search")) list.hidden = true; });
  document.addEventListener("keydown", function (ev) {
    if (ev.key === "/" && document.activeElement !== box && !/input|textarea/i.test(document.activeElement.tagName)) {
      ev.preventDefault();
      box.focus();
    }
  });
})();
