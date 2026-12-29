"""Downloads Stela's network snapshot and writes the compact copy bundled in the APK.
Same format Network.compact() writes on the phone when it refreshes."""
import json, pathlib, urllib.request
URL = "https://bus.stela.gal/wp-content/uploads/timebus-web/red/red.json"
OUT = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/red.json"

def enc(pts):
    out, pla, plo = [], 0, 0
    for lon, lat in pts:
        la, lo = round(lat * 1e5), round(lon * 1e5)
        for v in (la - pla, lo - plo):
            v = ~(v << 1) if v < 0 else v << 1
            while v >= 0x20:
                out.append(chr((0x20 | (v & 0x1F)) + 63)); v >>= 5
            out.append(chr(v + 63))
        pla, plo = la, lo
    return "".join(out)

d = json.load(urllib.request.urlopen(urllib.request.Request(URL, headers={"User-Agent": "Mozilla/5.0"})))
assert d["version"] == 1
o = {"v": 1, "lines": [{
        "id": int(l["codigo"]), "code": l["codigoPublico"], "name": l["nombre"], "bg": l["colorFondo"],
        "routes": [{"id": t["id"], "name": t["nombre"], "stops": [int(s["codigo"]) for s in t["paradas"]],
                    "shape": enc(t["recorrido"])} for t in l["trayectos"]]} for l in d["lineas"]],
     "stops": [[int(k), p["nombre"], p["posicion"][1], p["posicion"][0], [int(x) for x in p["lineas"]]]
               for k, p in d["paradas"].items()]}
OUT.write_text(json.dumps(o, ensure_ascii=False, separators=(",", ":")), encoding="utf8")
print(OUT, OUT.stat().st_size, len(o["lines"]), "lines", len(o["stops"]), "stops")
