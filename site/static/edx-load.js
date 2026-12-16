// Shows the E_DX load screen once per visit: later pages on this site skip it.
try { if (sessionStorage.getItem("edx-load")) document.documentElement.classList.add("edx-seen"); else sessionStorage.setItem("edx-load", "1"); } catch (e) {}
