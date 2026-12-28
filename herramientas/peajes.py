"""Arma android/app/src/main/assets/peajes.tsv: nombre, lat, lon, tarifa categoría I (carro) y de dónde sale (A id = ANI, I código = INVÍAS).
Datos abiertos de Colombia: INVÍAS (datos.gov.co 68qj-5xux, CC BY-SA 4.0) pone el punto; ANI (7gj8-j6i3) la tarifa al día de los concesionados.
La app refresca sola las tarifas con esos mismos identificadores (CubiPeajes.java); esto solo hace falta si aparecen peajes nuevos."""
import difflib, json, re, unicodedata, urllib.request
B = "https://www.datos.gov.co/resource/"
baja = lambda u: json.load(urllib.request.urlopen(urllib.request.Request(B + u, headers={"User-Agent": "robot-app"}), timeout=60))
clave = lambda s: re.sub(r"[^a-z0-9]", "", unicodedata.normalize("NFD", re.sub(r"\(.*?\)", "", s).lower()).encode("ascii", "ignore").decode())
OTRO = {"tucunica": "tucurinca", "pasodelatorre": "pasolatorre", "pintada": "lapintada"}   # el mismo peaje escrito distinto
inv = baja("68qj-5xux.json?$limit=2000"); ani = {clave(x["peaje"]): x for x in baja("7gj8-j6i3.json?$limit=5000&idcategoriatarifa=I")}
filas, usados = [], set()
for x in inv:
    n = x["nombre_peaje"].strip()
    if re.search(r"NO OPERATIVO|SINIESTRAD", n, re.I): continue
    k = clave(n); k = OTRO.get(k, k)
    if k not in ani and x.get("administrador") != "1": k = (difflib.get_close_matches(k, ani, 1, .88) or [k])[0]
    a = ani.get(k); lo, la = x["point"]["coordinates"]; cod = x.get("c_digo_peaje")
    if a: usados.add(k)
    n = re.sub(r"\s*\(.*?\)", "", n); n = n.title() if n.isupper() else n
    n = re.sub(r"\b(I{1,3})\b", lambda m: m[1].upper(), n, flags=re.I)
    filas.append((n, f"{la:.5f}", f"{lo:.5f}", str(int(float((a or {}).get("valor") or x.get("categoria_i") or 0))), "A" + a["idpeaje"] if a else "I" + cod if cod else "-"))
filas.sort()
with open("android/app/src/main/assets/peajes.tsv", "w", encoding="utf-8", newline="\n") as f: f.writelines("\t".join(r) + "\n" for r in filas)
print(len(filas), "peajes;", sum(r[4][0] == "A" for r in filas), "con tarifa ANI; sin tarifa:", [r[0] for r in filas if r[3] == "0"])
print("en la ANI pero sin punto:", [x["peaje"] for k, x in ani.items() if k not in usados])
