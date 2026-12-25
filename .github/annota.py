# Le annotazioni dicono quali prove .NET sono fallite senza aprire i log.
import os, re, sys
f = os.environ["RUNNER_TEMP"] + "/prove.txt"
testo = re.sub(r"\x1b\[[0-9;]*m", "", open(f, encoding="utf-8").read()) if os.path.exists(f) else ""
righe = [r for r in testo.splitlines() if r.strip()]
inizi = [i for i, r in enumerate(righe) if re.match(r"\s*failed ", r) or "[FAIL]" in r][:8] or [max(0, len(righe) - 25)]
for i in inizi:
    blocco = "\n".join(righe[i:i + 25])[:1500]
    print("::error title=" + sys.argv[1] + "::" + blocco.replace("%", "%25").replace("\r", "").replace("\n", "%0A"))
