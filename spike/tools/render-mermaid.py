# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Renders every ```mermaid block in the given Markdown files with Mermaid 11 in headless Chrome,
# reports each one's result, and saves a screenshot of them all:
#   python spike/tools/render-mermaid.py MERMAID_JS OUTDIR FILE.md...
# MERMAID_JS is a local copy of mermaid.min.js (Mermaid 11, from npm's mermaid@11 dist/); OUTDIR
# gets render.html, results.txt and diagrams.png. Exits 1 if any diagram fails to render.
import html
import json
import os
import re
import subprocess
import sys

CHROME = os.environ.get("CHROME", "C:/Program Files/Google/Chrome/Application/chrome.exe")


def main():
    if len(sys.argv) < 4:
        sys.exit("usage: render-mermaid.py MERMAID_JS OUTDIR FILE.md...")
    js, out, files = os.path.abspath(sys.argv[1]), os.path.abspath(sys.argv[2]), sys.argv[3:]
    os.makedirs(out, exist_ok=True)
    blocks = []
    for f in files:
        text = open(f, encoding="utf-8").read().replace("\r\n", "\n")
        for m in re.finditer(r"^```mermaid\n(.*?)^```", text, re.S | re.M):
            line = text.count("\n", 0, m.start()) + 1
            blocks.append({"where": "%s:%d" % (f, line), "src": m.group(1)})
    if not blocks:
        sys.exit("no mermaid blocks found")
    page = os.path.join(out, "render.html")
    with open(page, "w", encoding="utf-8") as p:
        p.write("<!doctype html><meta charset=utf-8><body style='background:#fff;width:1400px'>\n")
        p.write("<script src='%s'></script>\n" % html.escape("file:///" + js.replace("\\", "/")))
        p.write("<pre id=out>pending</pre><div id=d></div>\n<script>\n")
        v = re.search(r'version:"(1\d\.\d+\.\d+)"', open(js, encoding="utf-8").read())
        p.write("const VERSION=%s;\n" % json.dumps(v.group(1) if v else "unknown"))
        p.write("const blocks=%s;\n" % json.dumps(blocks))
        p.write("""(async()=>{
  mermaid.initialize({startOnLoad:false,securityLevel:'strict'});
  const res=[];
  for(let i=0;i<blocks.length;i++){
    const b=blocks[i];
    try{
      await mermaid.parse(b.src);
      const {svg}=await mermaid.render('m'+i,b.src);
      const h=document.createElement('h3');h.textContent=b.where;d.appendChild(h);
      const div=document.createElement('div');div.innerHTML=svg;d.appendChild(div);
      const bad=/Syntax error in text|class="error-(icon|text)"/.test(svg);
      res.push((bad?'FAIL ':'ok   ')+b.where+(bad?' (error graphic)':' ('+svg.length+' bytes of SVG)'));
    }catch(e){res.push('FAIL '+b.where+': '+String(e.message||e).replace(/\\s+/g,' ').slice(0,300));}
  }
  out.textContent='mermaid '+VERSION+'\\n'+res.join('\\n')+'\\ndone';
})();
</script>
""")
    url = "file:///" + page.replace("\\", "/")
    common = [CHROME, "--headless=new", "--disable-gpu", "--allow-file-access-from-files",
              "--virtual-time-budget=20000", "--user-data-dir=" + os.path.join(out, "profile")]
    dom = subprocess.run(common + ["--dump-dom", url], capture_output=True, text=True,
                         encoding="utf-8", timeout=120).stdout
    m = re.search(r"<pre id=\"out\">(.*?)</pre>", dom, re.S)
    result = html.unescape(m.group(1)) if m else "no result (page did not finish)"
    open(os.path.join(out, "results.txt"), "w", encoding="utf-8").write(result + "\n")
    print(result)
    subprocess.run(common + ["--window-size=1400,4200", "--hide-scrollbars",
                             "--screenshot=" + os.path.join(out, "diagrams.png"), url],
                   capture_output=True, timeout=120)
    print("out: " + out)
    sys.exit(0 if "\ndone" in result and "FAIL" not in result else 1)


main()
