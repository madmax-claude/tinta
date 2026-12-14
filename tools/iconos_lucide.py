"""Genera los íconos de Tinta (VectorDrawable) desde SVG de Lucide.

Uso: python3 -I tools/iconos_lucide.py <svg de lucide-icons/lucide/icons> app/src/main/res/drawable <carpeta de muestras>

Cada ícono se vuelve a dibujar como SVG en la carpeta de muestras, para compararlo con el original.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

STROKE = "1.75"

# ícono de Tinta -> ícono de Lucide
MAP = {
    "ic_add": "plus",
    "ic_back": "arrow-left",
    "ic_capture": "focus",
    "ic_chevron": "chevron-right",
    "ic_close": "x",
    "ic_cloud": "cloud",
    "ic_copy": "copy",
    "ic_crop": "crop",
    "ic_cube": "box",
    "ic_cut": "scissors",
    "ic_dark": "moon",
    "ic_delete": "trash",
    "ic_drag": "grip-vertical",
    "ic_duplicate": "copy-plus",
    "ic_edit": "pencil",
    "ic_eraser": "eraser",
    "ic_fit": "scan",
    "ic_folder_add": "folder-plus",
    "ic_folder": "folder",
    "ic_fullscreen": "maximize-2",
    "ic_fullscreen_exit": "minimize-2",
    "ic_graph": "chart-spline",
    "ic_grid": "grid-3x3",
    "ic_highlighter": "highlighter",
    "ic_image": "image",
    "ic_import": "download",
    "ic_laser": "laser",
    "ic_lasso": "lasso",
    "ic_light": "sun",
    "ic_link": "link",
    "ic_map": "share-2",
    "ic_marker": "brush",
    "ic_mic": "mic",
    "ic_more": "ellipsis-vertical",
    "ic_newline": "corner-down-left",
    "ic_notes": "notebook",
    "ic_pages": "file-plus",
    "ic_palette": "palette",
    "ic_paste": "clipboard-paste",
    "ic_pause": "pause",
    "ic_pen": "pen",
    "ic_play": "play",
    "ic_redo": "redo-2",
    "ic_remove": "minus",
    "ic_save": "image-down",
    "ic_search": "search",
    "ic_settings": "settings",
    "ic_share": "share",
    "ic_split": "columns-2",
    "ic_sticker": "sticker",
    "ic_stop": "square",
    "ic_surface": "axis-3d",
    "ic_swap": "arrow-left-right",
    "ic_text": "type",
    "ic_timer": "timer",
    "ic_undo": "undo-2",
    "ic_video": "video",
    "ic_zoom": "zoom-in",
}

NUM = r"[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?"
ARGS = {"M": 2, "L": 2, "H": 1, "V": 1, "C": 6, "S": 4, "Q": 4, "T": 2, "A": 7, "Z": 0}


def fmt(v):
    s = f"{v:.3f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def normalize(d):
    """Lee un d de SVG (con banderas de arco pegadas) y lo escribe con separadores."""
    out = []
    i = 0
    cmd = None
    first_rel = False
    n = len(d)

    def skip():
        nonlocal i
        while i < n and d[i] in " ,\t\n\r":
            i += 1

    def number():
        nonlocal i
        skip()
        m = re.compile(NUM).match(d, i)
        if not m:
            raise ValueError(f"número esperado en {i}: {d[i:i+12]!r}")
        i = m.end()
        return float(m.group())

    def flag():
        nonlocal i
        skip()
        if i < n and d[i] in "01":
            i += 1
            return d[i - 1]
        raise ValueError(f"bandera esperada en {i}: {d[i:i+12]!r}")

    while True:
        skip()
        if i >= n:
            break
        if d[i].isalpha():
            cmd = d[i]
            i += 1
            # El primer moveto de un trazo es absoluto aunque venga en minúscula; al juntar trazos
            # en un solo pathData, una "m" quedaría relativa al anterior.
            first_rel = not out and cmd == "m"
            if first_rel:
                cmd = "M"
            if cmd in "Zz":
                out.append(cmd)
                cmd = None
                continue
        elif cmd is None:
            raise ValueError(f"falta comando en {i}")
        k = ARGS[cmd.upper()]
        if cmd.upper() == "A":
            vals = [fmt(number()), fmt(number()), fmt(number()), flag(), flag(), fmt(number()), fmt(number())]
        else:
            vals = [fmt(number()) for _ in range(k)]
        out.append(cmd + " ".join(vals))
        # Después de un moveto, los pares que siguen son lineto (relativos si el moveto lo era).
        if cmd == "M" and first_rel:
            cmd = "l"
            first_rel = False
        elif cmd == "M":
            cmd = "L"
        elif cmd == "m":
            cmd = "l"
    return " ".join(out)


def f(el, a, default=0.0):
    v = el.get(a)
    return float(v) if v is not None else default


def to_path(el):
    tag = el.tag.split("}")[-1]
    if tag == "path":
        return normalize(el.get("d"))
    if tag == "circle":
        cx, cy, r = f(el, "cx"), f(el, "cy"), f(el, "r")
        return f"M{fmt(cx - r)} {fmt(cy)} a{fmt(r)} {fmt(r)} 0 1 0 {fmt(2 * r)} 0 a{fmt(r)} {fmt(r)} 0 1 0 {fmt(-2 * r)} 0"
    if tag == "ellipse":
        cx, cy, rx, ry = f(el, "cx"), f(el, "cy"), f(el, "rx"), f(el, "ry")
        return f"M{fmt(cx - rx)} {fmt(cy)} a{fmt(rx)} {fmt(ry)} 0 1 0 {fmt(2 * rx)} 0 a{fmt(rx)} {fmt(ry)} 0 1 0 {fmt(-2 * rx)} 0"
    if tag == "rect":
        x, y, w, h = f(el, "x"), f(el, "y"), f(el, "width"), f(el, "height")
        rx = el.get("rx")
        ry = el.get("ry")
        rx = float(rx) if rx is not None else (float(ry) if ry is not None else 0.0)
        ry = float(ry) if ry is not None else rx
        rx, ry = min(rx, w / 2), min(ry, h / 2)
        if rx == 0:
            return f"M{fmt(x)} {fmt(y)} h{fmt(w)} v{fmt(h)} h{fmt(-w)} Z"
        a = lambda ex, ey: f"A{fmt(rx)} {fmt(ry)} 0 0 1 {fmt(ex)} {fmt(ey)}"
        return " ".join([
            f"M{fmt(x + rx)} {fmt(y)}", f"H{fmt(x + w - rx)}", a(x + w, y + ry),
            f"V{fmt(y + h - ry)}", a(x + w - rx, y + h), f"H{fmt(x + rx)}", a(x, y + h - ry),
            f"V{fmt(y + ry)}", a(x + rx, y), "Z",
        ])
    if tag == "line":
        return f"M{fmt(f(el, 'x1'))} {fmt(f(el, 'y1'))} L{fmt(f(el, 'x2'))} {fmt(f(el, 'y2'))}"
    if tag in ("polyline", "polygon"):
        nums = [float(v) for v in re.findall(NUM, el.get("points"))]
        pts = [f"{fmt(nums[j])} {fmt(nums[j + 1])}" for j in range(0, len(nums), 2)]
        s = "M" + pts[0] + "".join(" L" + p for p in pts[1:])
        return s + (" Z" if tag == "polygon" else "")
    raise ValueError(f"elemento no soportado: {tag}")


def convert(svg):
    root = ET.parse(svg).getroot()
    assert root.get("viewBox") == "0 0 24 24", root.get("viewBox")
    strokes, fills = [], []
    for el in root.iter():
        tag = el.tag.split("}")[-1]
        if tag == "svg":
            continue
        if el.get("transform"):
            raise ValueError(f"{svg.name}: transform no soportado")
        p = to_path(el)
        fill = el.get("fill")
        if fill and fill != "none":
            fills.append(p)
        # El trazo se hereda del svg aunque el elemento tenga relleno.
        if el.get("stroke") != "none":
            strokes.append(p)
    return strokes, fills


def vector(name, lucide, strokes, fills):
    parts = [
        '<?xml version="1.0" encoding="utf-8"?>',
        f'<!-- Ícono «{lucide}» de Lucide (ISC; licencia en assets/iconos/LICENSE-lucide.txt), con trazo de {STROKE}. -->',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        '    android:width="24dp"',
        '    android:height="24dp"',
        '    android:tint="?android:attr/textColorPrimary"',
        '    android:viewportWidth="24"',
        '    android:viewportHeight="24">',
    ]
    if strokes:
        parts += [
            "    <path",
            f'        android:pathData="{" ".join(strokes)}"',
            '        android:strokeColor="#FF000000"',
            '        android:strokeLineCap="round"',
            '        android:strokeLineJoin="round"',
            f'        android:strokeWidth="{STROKE}" />',
        ]
    for p in fills:
        parts += ["    <path", '        android:fillColor="#FF000000"', f'        android:pathData="{p}" />']
    parts.append("</vector>")
    return "\n".join(parts) + "\n"


def preview_svg(xml_text, ink):
    """Vuelve a leer el XML generado y lo dibuja como SVG: prueba la conversión de punta a punta."""
    root = ET.fromstring(xml_text.split("\n", 1)[1])
    ns = "{http://schemas.android.com/apk/res/android}"
    body = []
    for p in root:
        d = p.get(ns + "pathData")
        if p.get(ns + "strokeColor"):
            body.append(f'<path d="{d}" fill="none" stroke="{ink}" stroke-width="{STROKE}" stroke-linecap="round" stroke-linejoin="round"/>')
        else:
            body.append(f'<path d="{d}" fill="{ink}"/>')
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="24" height="24">{"".join(body)}</svg>'


def main():
    src, dst, prev = (Path(a) for a in sys.argv[1:4])
    prev.mkdir(parents=True, exist_ok=True)
    for name, lucide in MAP.items():
        strokes, fills = convert(src / f"{lucide}.svg")
        text = vector(name, lucide, strokes, fills)
        (dst / f"{name}.xml").write_text(text, encoding="utf-8")
        for tag, ink in (("claro", "#2B3A55"), ("oscuro", "#E3E8F0")):
            (prev / f"{name}.{tag}.svg").write_text(preview_svg(text, ink), encoding="utf-8")
    print(len(MAP), "íconos")


main()
