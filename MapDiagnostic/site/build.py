"""Build the offline documentation bundle from MapDiagnostic (Python 3.10+, Pandoc, dot)."""

import argparse
import base64
import gzip
import html
import json
import re
import subprocess
from pathlib import Path
from urllib.parse import quote, unquote

SITE = Path(__file__).resolve().parent
DOCS = SITE.parent
PROJECT = DOCS.parent
GITHUB = "https://github.com/evgengoldwar/Wayfarer-s-Map"
ASSETS = PROJECT / "src/main/resources/assets/wayfarmap"


def diagram(match):
    """Render the flowchart subset in the audit. Fail visibly on unsupported syntax."""
    lines = html.unescape(match[1]).splitlines()
    direction = {"flowchart LR": "LR", "flowchart TD": "TB"}[lines[0].strip()]
    dot = [
        "digraph {",
        f'graph [rankdir={direction},bgcolor="transparent",nodesep=0.25,ranksep=0.42,pad=0.15];',
        'node [shape=box,style="filled,rounded",fillcolor="#e8f6f1",color="#aacfc3",'
        'fontcolor="#153f40",fontname="DejaVu Sans",fontsize=11,margin="0.14,0.10"];',
        'edge [color="#377570",fontcolor="#24605c",fontname="DejaVu Sans",fontsize=10,arrowsize=0.65];',
    ]
    for line in lines[1:]:
        for node, label in re.findall(r'(\w+)\["([^"]+)"\]', line):
            dot.append(f'{node} [label="{label}"];')
        edge = re.sub(r'\["[^"]+"\]', "", line).strip()
        if not edge:
            continue
        parts = re.fullmatch(r'(\w+) (<?-->)\s*(?:\|([^|]+)\|)?\s*(\w+)', edge)
        if not parts:
            raise ValueError(f"Unknown Mermaid edge: {line}")
        src, arrow, label, dest = parts.groups()
        direction = "both" if arrow == "<-->" else "forward"
        dot.append(f'{src} -> {dest} [dir={direction},label={json.dumps(label or "", ensure_ascii=False)}];')
    dot.append("}")
    svg = subprocess.check_output(["dot", "-Tsvg"], input="\n".join(dot).encode()).decode()
    svg = re.sub(r' id="[^"]+"|<!--.*?-->', "", svg[svg.index("<svg"):], flags=re.S)
    return '<figure tabindex="0" aria-label="Схема связей">' + svg + "</figure>"


def module_list(index):
    modules = []
    group = None
    for line in index.splitlines():
        if line.startswith("## "):
            group = line[3:]
        if not line.startswith("| ["):
            continue
        fields = [cell.strip() for cell in line.strip("|").split("|")]
        link = re.fullmatch(r"\[(.+?)\]\(\w+/(\w+)\.md#([-\w]+)\)", fields[0])
        if not link or len(fields) != 8:
            continue
        name, page, anchor = link.groups()
        files, total, code, reflection, rating, tests, methods = fields[1:]
        modules.append(dict(name=name, group=group, page=page, anchor=anchor,
                            files=int(files), lines=int(total.replace(" ", "")),
                            code=int(code.replace(" ", "")), reflection=reflection == "Да",
                            rating=int(rating.split("/")[0]), tests=int(tests), methods=int(methods)))
    if len(modules) != int(re.search(r"\[Все (\d+) модул", index)[1]):
        raise ValueError("Check module tables in README.md")
    return modules


def library():
    """Include the player-facing docs as well as the architecture audit."""
    guide = PROJECT / "README.md"
    text = guide.read_text(encoding="utf-8")
    # Keep badge destinations, without fetching badges or duplicating the generated TOC.
    text = re.sub(r"!\[([^\]]+)\]\([^)]+\)", r"\1", text)
    text = re.sub(r"(?ms)^\[Features\].*?^</div>", "</div>", text)
    yield "Guide", "Установка и возможности мода · EN", guide, text

    handler = (PROJECT / "src/main/java/WayFarMap/client/KeyHandler.java").read_text(encoding="utf-8")
    defaults = {"EQUALS": "=", "MINUS": "−"}
    keys = {key: defaults.get(code, code) for key, code in
            re.findall(r'new KeyBinding\(\s*"key\.wayfarmap\.(\w+)",\s*Keyboard.KEY_(\w+)', handler)}
    keys.update(dict.fromkeys(re.findall(r'unbound\("(\w+)"', handler), "—"))
    languages = {"ru_RU": "RU", "en_US": "EN", "uk_UA": "UK", "zh_CN": "ZH"}
    for locale, lang in languages.items():
        path = ASSETS / "help" / f"{locale}.txt"
        help_text = path.read_text(encoding="utf-8")
        help_text = re.sub(r"^# \{icon:\w+\} ", "## ", help_text, flags=re.M)
        help_text = re.sub("\u00a7[0-9a-fr]", "", help_text)
        help_text = re.sub(r"\{key:(\w+)\}", lambda m: f"<kbd>{keys[m[1]]}</kbd>", help_text)
        intro = ("На странице указаны исходные назначения клавиш. Знак <kbd>—</kbd> означает, "
                 "что клавишу можно выбрать в настройках управления Minecraft.")
        name = f"Руководство игрока · {lang}"
        yield "Help" + lang, name, path, f"# {name}\n\n{intro}\n\n{help_text}"
    yield "Themes", "Оформление и темы · EN", ASSETS / "custom_themes/README.md", None
    for path in sorted((ASSETS / "changelog").glob("*.md"), reverse=True):
        lang = languages[path.stem]
        name = f"История версий · {lang}"
        text = re.sub(r"<!--.*?-->", "", path.read_text(encoding="utf-8"), flags=re.S)
        text = re.sub(r"^#", "##", text, flags=re.M)
        yield "Changelog" + lang, name, path, f"# {name}\n\n{text}"
    yield "TestedMods", "Проверенные моды · EN", PROJECT / "tested-mods.txt", None
    for key, name, file in [
        ("Pipeline3D", "Как строится 3D-карта", "3d-map-pipeline-report.txt"),
        ("Archive3D", "Прежняя архитектура 3D-карты · Архив", "3d-map-architecture-report.txt"),
    ]:
        path = PROJECT / file
        text = path.read_text(encoding="utf-8")
        text = re.sub(r"^[=-]{5,}$", "", text, flags=re.M)
        paragraphs = []
        for paragraph in re.split(r"\n\s*\n", text.strip()):
            if re.fullmatch(r"\d+\. [^\n]+", paragraph):
                paragraphs.append("## " + paragraph)
            else:
                body = html.escape(paragraph).replace("3d-map-pipeline-report.txt",
                    '<a href="#p/Pipeline3D">3d-map-pipeline-report.txt</a>')
                paragraphs.append('<p class="report">' + body + '</p>')
        yield key, name, path, "# " + name + "\n\n" + "\n\n".join(paragraphs)


def render(path, revision, markdown=None):
    def link(match):
        url = html.unescape(match[1])
        if url.startswith("#p/"):
            return match[0]
        if url.startswith(("https://", "http://", "mailto:")):
            return match[0] + ' target="_blank" rel="noopener noreferrer"'
        filename, _, anchor = url.partition("#")
        dest = (path.parent / unquote(filename)).resolve(strict=True) if filename else path
        if dest.is_relative_to(DOCS):
            if dest.suffix == ".tsv":
                return f'href="#data/{dest.stem}"'
            route = "#p/" + dest.stem + ("/" + unquote(anchor) if anchor else "")
            return f'href="{html.escape(route)}"'
        kind = "tree" if dest.is_dir() else "blob"
        location = quote(dest.relative_to(PROJECT).as_posix()) + ("#" + anchor if anchor else "")
        return (f'href="{GITHUB}/{kind}/{revision}/{location}" '
                'target="_blank" rel="noopener noreferrer"')

    source = subprocess.check_output(
        ["pandoc", "-f", "gfm", "-t", "html5", "--wrap=none"],
        input=path.read_bytes() if markdown is None else markdown.encode()
    ).decode()
    source = re.sub(r'href="([^"]+)"', link, source)
    source = re.sub(r'<pre class="mermaid"><code>(.*?)</code></pre>', diagram, source, flags=re.S)
    source = re.sub(r'<p><a id="([^"]+)"></a></p>', r'<span class="anchor" id="\1"></span>', source)

    def wrap_table(match):
        columns = len(re.findall(r"<th[ >]", match[0]))
        width = 145 * columns
        return (f'<div class="table-wrap" tabindex="0"><table data-cols="{columns}" '
                f'style="min-width:{width}px">' + match[0][7:] + "</div>")

    source = re.sub(r"<table>.*?</table>", wrap_table, source, flags=re.S)
    # Search links can point directly at a paragraph or a row in a large table.
    numbers = iter(range(1, len(source)))
    return re.sub(r'<(p|li|tr|pre)(?=[ >])(?![^>]* id=")',
                  lambda m: f'<{m[1]} id="text-{next(numbers)}"', source)


def collect():
    index = (DOCS / "README.md").read_text(encoding="utf-8")
    revision = re.search(r"/tree/([a-f0-9]{40})", index)[1]
    sections = {}
    pages = {"README": dict(section="", name="Сводный отчёт",
                            html=render(DOCS / "README.md", revision))}
    paths = {DOCS / "README.md"}
    nav = index.split("## Навигация\n", 1)[1].split("\n## ", 1)[0]
    for name, folder, page in re.findall(r"\[([^\]]+)\]\((\w+)/(\w+)\.md\)", nav):
        path = DOCS / folder / f"{page}.md"
        sections.setdefault(folder, []).append(page)
        pages[page] = dict(section=folder, name=name, html=render(path, revision))
        paths.add(path)
    missing = set(DOCS.rglob("*.md")) - paths
    if missing or len(paths) != len(pages):
        raise ValueError(f"Check navigation for missing or duplicate articles: {missing}")
    sections["Library"] = []
    for key, name, path, markdown in library():
        sections["Library"].append(key)
        pages[key] = dict(section="Library", name=name, html=render(path, revision, markdown))
    tables = {p.stem: p.read_bytes().decode("utf-8") for p in sorted(DOCS.rglob("*.tsv"))}
    modules = module_list(index)
    anchors = {key: re.findall(r' id="([^"]+)"', page["html"]) for key, page in pages.items()}
    for key, ids in anchors.items():
        if len(set(ids)) != len(ids):
            raise ValueError(f"Duplicate anchors on {key}")
        for page, anchor in re.findall(r'href="#p/(\w+)/?([^"]*)"', pages[key]["html"]):
            if page not in pages or (anchor and anchor not in anchors[page]):
                raise ValueError(f"Broken link on {key}: {page} {anchor}")
        for table in re.findall(r'href="#data/(\w+)"', pages[key]["html"]):
            if table not in tables:
                raise ValueError(f"Missing TSV: {table}")
    for mod in modules:
        if mod["anchor"] not in anchors[mod["page"]]:
            raise ValueError(mod)
    checks = int(re.search(r"выполнили (\d+) провер", index)[1])
    print(f"{len(pages)} pages, {len(modules)} modules, {len(tables)} tables, "
          f"{sum(p['html'].count('<figure') for p in pages.values())} diagrams")
    return dict(pages=pages, sections=sections, tables=tables, modules=modules,
                checks=checks, revision=revision, github=GITHUB)


def standalone(dest):
    """Embed the exact same assets for a single-file, double-clickable edition."""
    def asset(match):
        path = SITE / match[0]
        mime = {".webp": "image/webp", ".png": "image/png", ".woff2": "font/woff2",
                ".svg": "image/svg+xml"}[path.suffix]
        return "data:" + mime + ";base64," + base64.b64encode(path.read_bytes()).decode()

    def inline(text):
        return re.sub(r'assets/[\w.-]+\.(?:webp|woff2|png|svg)', asset, text)

    document = (SITE / "index.html").read_text(encoding="utf-8")
    css = (SITE / "styles.css").read_text(encoding="utf-8")
    document = document.replace('<link rel="stylesheet" href="styles.css">',
                                f"<style>{css}</style>")
    for script in ("content.js", "icons.js", "app.js"):
        js = (SITE / script).read_text(encoding="utf-8")
        document = document.replace(f'<script src="{script}"></script>', f"<script>{js}</script>")
    licenses = "\n".join(p.read_text(encoding="utf-8")
                         for p in sorted((SITE / "assets").glob("*-LICENSE.txt")))
    document = document.replace("</body>", f'<template id="licenses">{html.escape(licenses)}</template></body>')
    dest.write_text(inline(document), encoding="utf-8")
    print(dest, dest.stat().st_size, "bytes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--standalone", type=Path, help="Also write a single self-contained HTML file")
    args = parser.parse_args()
    payload = json.dumps(collect(), ensure_ascii=False, separators=(",", ":")).encode()
    archive = base64.b64encode(gzip.compress(payload, mtime=0)).decode()
    (SITE / "content.js").write_text(f'// Generated by build.py\nwindow.docsArchive = "{archive}";\n',
                                     encoding="utf-8")
    if args.standalone:
        standalone(args.standalone)
