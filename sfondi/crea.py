#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""«Sfondi per Plancia», the page outside the app: one file, with the app's own editor (assets/tft/sfondo.js) inside.
   python3 sfondi/crea.py sfondi.html"""
import base64, pathlib, sys
here = pathlib.Path(__file__).parent; tft = here.parent / 'app/src/main/assets/tft'
face = lambda f, css: f"@font-face{{font-family:{css};font-display:swap;src:url(data:font/woff2;base64,{base64.b64encode((tft / 'fonts' / (f + '.woff2')).read_bytes()).decode()}) format('woff2')}}"
fonts = '\n'.join([face('inter-latin-400-normal', 'Inter;font-weight:400'), face('inter-latin-700-normal', 'Inter;font-weight:600 800'), face('barlow-condensed-latin-800-italic', 'Barlow;font-style:italic;font-weight:800')])
page = (here / 'pagina.html').read_text()
for mark, text in {'/*FONTS*/': fonts, '/*EDITOR*/': (tft / 'sfondo.css').read_text(), '/*SFONDO*/': (tft / 'sfondo.js').read_text()}.items():
    assert page.count(mark) == 1, mark
    page = page.replace(mark, text)
pathlib.Path(sys.argv[1]).write_text(page)
