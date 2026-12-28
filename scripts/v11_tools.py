#!/usr/bin/env python3
"""Внешние проверки для тестов :core v1.1 (вызываются из JUnit через ProcessBuilder).

  v11_tools.py check FILE              — pikepdf (libqpdf) синтаксис, pypdf strict, qpdf --check (если есть)
  v11_tools.py diff A B [ZOOM]         — рендер PyMuPDF всех страниц с аннотациями; по каждой странице
                                          «page N maxdiff M count K» (K — пикселей с разницей > 48)
  v11_tools.py pixel FILE PAGE X Y [ZOOM] — RGB пикселя в точке (X, Y) видимой страницы, pt (Y вниз)
Печатает результат в stdout; код возврата 0 — успех, 1 — проблема, 2 — нет модуля.
PyMuPDF (AGPL) используется только здесь, в проверках, в проект не входит.
"""
import shutil
import subprocess
import sys


def check(path):
    ok = True
    try:
        import pikepdf
        from pypdf import PdfReader
    except ImportError as e:
        print("NOMODULE", e)
        return 2
    with pikepdf.open(path) as pdf:
        problems = pdf.check_pdf_syntax() if hasattr(pdf, "check_pdf_syntax") else pdf.check()
        for p in problems:
            print("pikepdf:", p)
            ok = False
        print("pikepdf pages", len(pdf.pages))
    r = PdfReader(path, strict=True)
    for p in r.pages:
        p.get("/Annots")
        _ = p.mediabox
    print("pypdf pages", len(r.pages))
    if shutil.which("qpdf"):
        res = subprocess.run(["qpdf", "--check", path], capture_output=True, text=True)
        # 0 — без ошибок, 3 — только предупреждения (тоже считаем проблемой)
        if res.returncode != 0:
            print("qpdf:", res.returncode, res.stdout[-2000:], res.stderr[-2000:])
            ok = False
        else:
            print("qpdf OK")
    return 0 if ok else 1


def render(path, zoom):
    import pymupdf
    import numpy as np
    d = pymupdf.open(path)
    out = []
    for pg in d:
        pm = pg.get_pixmap(matrix=pymupdf.Matrix(zoom, zoom), annots=True, alpha=False)
        out.append(np.frombuffer(pm.samples, np.uint8).reshape(pm.h, pm.w, pm.n)[:, :, :3].astype(int))
    return out


def diff(a, b, zoom):
    try:
        import pymupdf  # noqa: F401
        import numpy  # noqa: F401
    except ImportError as e:
        print("NOMODULE", e)
        return 2
    ra, rb = render(a, zoom), render(b, zoom)
    if len(ra) != len(rb):
        print("pages differ", len(ra), len(rb))
        return 1
    for i, (x, y) in enumerate(zip(ra, rb)):
        if x.shape != y.shape:
            print("page", i, "shape", x.shape, y.shape)
            return 1
        d = abs(x - y).max(axis=2)
        print("page", i, "maxdiff", int(d.max()), "count", int((d > 48).sum()))
    return 0


def pixel(path, page, x, y, zoom):
    try:
        import pymupdf  # noqa: F401
        import numpy  # noqa: F401
    except ImportError as e:
        print("NOMODULE", e)
        return 2
    arr = render(path, zoom)[page]
    r, g, b = arr[int(y * zoom), int(x * zoom)]
    print(int(r), int(g), int(b))
    return 0


def main(argv):
    cmd = argv[0]
    if cmd == "check":
        return check(argv[1])
    if cmd == "diff":
        return diff(argv[1], argv[2], float(argv[3]) if len(argv) > 3 else 1.0)
    if cmd == "pixel":
        return pixel(argv[1], int(argv[2]), float(argv[3]), float(argv[4]), float(argv[5]) if len(argv) > 5 else 1.0)
    print("unknown command", cmd)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
