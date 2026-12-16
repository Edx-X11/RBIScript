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
