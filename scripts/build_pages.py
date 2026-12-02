#!/usr/bin/env python3
"""Static documentation site builder and link/anchor verifier for PortalForge.

Converts every Markdown (.md) file in the repository into styled static HTML
pages under `_site/` (mapping `README.md` to both `index.html` and `README.html`),
rewrites relative links (`.md` -> `.html`, repo source files -> GitHub blob URLs),
renders Mermaid diagrams, preserves assets, and validates every local link,
asset path, and `#fragment` anchor when invoked with `--check`.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from html import escape, unescape
from html.parser import HTMLParser
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import sys
from typing import Iterable
from urllib.parse import unquote, urlparse

try:
    import markdown
    from markdown.extensions.toc import TocExtension
except ImportError as exc:  # pragma: no cover - surfaced clearly in CI/local runs
    sys.stderr.write(
        "Missing Python package 'markdown'. Install with: pip install markdown\n"
    )
    raise SystemExit(2) from exc


REPO_OWNER = "Byte-Craftsman-Alpha"
REPO_NAME = "PortalForge"
DEFAULT_BRANCH = "main"
GITHUB_REPO_URL = f"https://github.com/{REPO_OWNER}/{REPO_NAME}"
GITHUB_BLOB_BASE = f"{GITHUB_REPO_URL}/blob/{DEFAULT_BRANCH}"
OWNER_AVATAR_URL = "https://avatars.githubusercontent.com/u/87667895?v=4"

IGNORED_DIRS = {
    ".git",
    ".github",
    ".gradle",
    "_site",
    "android",
    "build",
    "dist",
    "ios",
    "node_modules",
    "tools",
}

ASSET_DIRS = ("assets", "docs/assets")

NAV_GROUPS: list[tuple[str, list[tuple[str, str]]]] = [
    (
        "Overview",
        [
            ("README.md", "Home & Overview"),
            ("docs/USER_GUIDE.md", "User Guide"),
        ],
    ),
    (
        "Engineering",
        [
            ("docs/ARCHITECTURE.md", "Architecture"),
            ("docs/SECURITY.md", "Security & Privacy"),
        ],
    ),
    (
        "Project",
        [
            ("CHANGELOG.md", "Changelog"),
            ("CONTRIBUTING.md", "Contributing"),
            ("AGENTS.md", "Expo Agent Notes"),
        ],
    ),
]


def github_slugify(value: str, separator: str = "-") -> str:
    """Match GitHub Flavored Markdown heading ID generation."""
    cleaned = re.sub(r"<[^>]+>", "", value)
    cleaned = unescape(cleaned).strip().lower()
    cleaned = re.sub(r"[^a-z0-9 _-]", "", cleaned)
    return cleaned.replace(" ", separator)


def discover_markdown_files(repo_root: Path) -> list[Path]:
    """Return sorted repo-relative Paths for every tracked-area Markdown file."""
    found: list[Path] = []
    for dirpath, dirnames, filenames in os.walk(repo_root):
        dirnames[:] = sorted(
            d for d in dirnames if d not in IGNORED_DIRS and not d.startswith(".expo")
        )
        for name in sorted(filenames):
            if name.lower().endswith(".md"):
                full = Path(dirpath) / name
                found.append(full.relative_to(repo_root))
    return sorted(found, key=lambda p: (str(p) != "README.md", str(p)))


def output_rel_for_md(md_rel: Path) -> PurePosixPath:
    """Map a repo-relative `.md` path to its canonical `_site/` HTML path."""
    posix = PurePosixPath(md_rel.as_posix())
    if posix.as_posix() == "README.md":
        return PurePosixPath("index.html")
    return posix.with_suffix(".html")


def relative_href(from_html: PurePosixPath, to_html: PurePosixPath) -> str:
    """Compute a POSIX relative link from one `_site/` HTML file to another."""
    from_dir = from_html.parent.as_posix() or "."
    rel = os.path.relpath(to_html.as_posix(), start=from_dir)
    return rel.replace("\\", "/")


def extract_mermaid_blocks(md_text: str) -> tuple[str, list[str]]:
    """Replace fenced ```mermaid blocks with tokens before Markdown parsing."""
    blocks: list[str] = []
    pattern = re.compile(r"(?m)^[ \t]*```mermaid[ \t]*\n(.*?)^[ \t]*```[ \t]*$")

    def _repl(match: re.Match[str]) -> str:
        idx = len(blocks)
        blocks.append(match.group(1).rstrip("\n"))
        return f"\n\n<!--MERMAID_TOKEN_{idx}-->\n\n"

    return pattern.sub(_repl, md_text), blocks


def restore_mermaid_blocks(html_text: str, blocks: list[str]) -> str:
    """Substitute placeholder tokens with `<pre class="mermaid">` containers."""
    for idx, diagram in enumerate(blocks):
        snippet = (
            '<div class="mermaid-card">'
            f'<pre class="mermaid">{escape(diagram)}</pre>'
            "</div>"
        )
        token = f"<!--MERMAID_TOKEN_{idx}-->"
        html_text = html_text.replace(f"<p>{token}</p>", snippet).replace(token, snippet)
    return html_text


def rewrite_target(
    raw_url: str,
    src_md_rel: Path,
    src_html_rel: PurePosixPath,
    repo_root: Path,
    md_set: set[str],
    copied_prefixes: tuple[str, ...],
) -> str:
    """Rewrite a URL found inside `src_md_rel` for the generated static site."""
    url = raw_url.strip()
    if not url or url.startswith("#"):
        return url

    parsed = urlparse(url)
    if parsed.scheme in {"http", "https", "mailto", "tel", "data", "javascript"}:
        return url
    if url.startswith("//"):
        return url

    path_part = unquote(parsed.path)
    fragment = f"#{parsed.fragment}" if parsed.fragment else ""
    if not path_part:
        return fragment or url

    src_dir = PurePosixPath(src_md_rel.as_posix()).parent
    joined = PurePosixPath(os.path.normpath((src_dir / path_part).as_posix()))
    normalized = joined.as_posix().lstrip("./")
    if normalized == ".":
        normalized = ""

    # 1. Link to another Markdown document -> rewrite to generated `.html`
    if normalized in md_set:
        target_html = output_rel_for_md(Path(normalized))
        return f"{relative_href(src_html_rel, target_html)}{fragment}"

    # 2. Link to a static asset copied into `_site/` (images, icons, etc.)
    if any(normalized == pref or normalized.startswith(f"{pref}/") for pref in copied_prefixes):
        return f"{relative_href(src_html_rel, PurePosixPath(normalized))}{fragment}"

    # 3. Link to a real repository source file/license/etc. -> GitHub blob URL
    candidate = repo_root / normalized
    if candidate.is_file():
        return f"{GITHUB_BLOB_BASE}/{normalized}{fragment}"
    if candidate.is_dir():
        return f"{GITHUB_REPO_URL}/tree/{DEFAULT_BRANCH}/{normalized}{fragment}"

    return url


def rewrite_markdown_links(
    md_text: str,
    src_md_rel: Path,
    src_html_rel: PurePosixPath,
    repo_root: Path,
    md_set: set[str],
    copied_prefixes: tuple[str, ...],
) -> str:
    """Rewrite Markdown `[label](url)` links outside fenced code blocks."""
    lines = md_text.splitlines(keepends=True)
    out: list[str] = []
    in_fence = False
    fence_marker = ""
    link_re = re.compile(r"(!?\[[^\]]*\]\()([^)\s]+)(\s*(?:\"[^\"]*\"|'[^']*')?\))")

    for line in lines:
        stripped = line.lstrip()
        if stripped.startswith("```") or stripped.startswith("~~~"):
            marker = stripped[:3]
            if not in_fence:
                in_fence = True
                fence_marker = marker
            elif marker == fence_marker:
                in_fence = False
                fence_marker = ""
            out.append(line)
            continue

        if in_fence:
            out.append(line)
            continue

        def _sub(match: re.Match[str]) -> str:
            prefix, url, suffix = match.groups()
            new_url = rewrite_target(
                url, src_md_rel, src_html_rel, repo_root, md_set, copied_prefixes
            )
            return f"{prefix}{new_url}{suffix}"

        out.append(link_re.sub(_sub, line))

    return "".join(out)


def rewrite_html_attributes(
    html_text: str,
    src_md_rel: Path,
    src_html_rel: PurePosixPath,
    repo_root: Path,
    md_set: set[str],
    copied_prefixes: tuple[str, ...],
) -> str:
    """Rewrite `href="..."` and `src="..."` attributes inside raw HTML blocks."""
    attr_re = re.compile(r'((?:href|src)\s*=\s*)(["\'])([^"\']+)(\2)')

    def _sub(match: re.Match[str]) -> str:
        prefix, quote, url, closing = match.groups()
        new_url = rewrite_target(
            url, src_md_rel, src_html_rel, repo_root, md_set, copied_prefixes
        )
        return f"{prefix}{quote}{new_url}{closing}"

    return attr_re.sub(_sub, html_text)


@dataclass
class DocRender:
    md_rel: Path
    html_rel: PurePosixPath
    title: str
    body_html: str
    toc_tokens: list[dict]


def extract_title(md_text: str, md_rel: Path) -> str:
    """Derive a readable page title from the first heading or file stem."""
    for line in md_text.splitlines():
        m = re.match(r"^#\s+(.+)$", line.strip())
        if m:
            return re.sub(r"`([^`]+)`", r"\1", m.group(1)).strip()
        h1 = re.search(r"<h1[^>]*>([^<]+)</h1>", line, re.IGNORECASE)
        if h1:
            return unescape(h1.group(1)).strip()
    if md_rel.as_posix() == "README.md":
        return "PortalForge Documentation"
    return md_rel.stem.replace("_", " ").title()


def flatten_toc(tokens: Iterable[dict]) -> list[tuple[int, str, str]]:
    """Flatten nested toc_tokens from Python-Markdown into (level, id, name)."""
    flat: list[tuple[int, str, str]] = []
    for tok in tokens:
        level = int(tok.get("level", 2))
        if 2 <= level <= 3:
            flat.append((level, tok["id"], tok["name"]))
        children = tok.get("children") or []
        if children:
            flat.extend(flatten_toc(children))
    return flat


def render_markdown_doc(
    md_rel: Path,
    repo_root: Path,
    md_set: set[str],
    copied_prefixes: tuple[str, ...],
) -> DocRender:
    """Convert one Markdown file into inner HTML + TOC metadata."""
    html_rel = output_rel_for_md(md_rel)
    raw_md = (repo_root / md_rel).read_text(encoding="utf-8")
    title = extract_title(raw_md, md_rel)

    no_mermaid_md, mermaid_blocks = extract_mermaid_blocks(raw_md)
    rewritten_md = rewrite_markdown_links(
        no_mermaid_md, md_rel, html_rel, repo_root, md_set, copied_prefixes
    )

    md_engine = markdown.Markdown(
        extensions=[
            "tables",
            "fenced_code",
            "attr_list",
            "md_in_html",
            "sane_lists",
            TocExtension(slugify=github_slugify, permalink=False, toc_depth="2-4"),
        ]
    )
    body_html = md_engine.convert(rewritten_md)
    body_html = restore_mermaid_blocks(body_html, mermaid_blocks)
    body_html = rewrite_html_attributes(
        body_html, md_rel, html_rel, repo_root, md_set, copied_prefixes
    )

    return DocRender(
        md_rel=md_rel,
        html_rel=html_rel,
        title=title,
        body_html=body_html,
        toc_tokens=getattr(md_engine, "toc_tokens", []),
    )


def build_sidebar_html(
    current_html: PurePosixPath, all_md_rels: list[Path]
) -> str:
    """Generate grouped navigation HTML for the left sidebar."""
    listed: set[str] = set()
    sections: list[str] = []

    for group_title, items in NAV_GROUPS:
        links_html: list[str] = []
        for md_str, label in items:
            md_path = Path(md_str)
            if md_path not in all_md_rels:
                continue
            listed.add(md_str)
            target_html = output_rel_for_md(md_path)
            href = relative_href(current_html, target_html)
            active_cls = " active" if target_html == current_html else ""
            links_html.append(
                f'<a class="nav-link{active_cls}" href="{escape(href)}">{escape(label)}</a>'
            )
        if links_html:
            sections.append(
                f'<div class="nav-group"><div class="nav-title">{escape(group_title)}</div>'
                + "".join(links_html)
                + "</div>"
            )

    extras = [p for p in all_md_rels if p.as_posix() not in listed]
    if extras:
        extra_links = []
        for p in extras:
            target_html = output_rel_for_md(p)
            href = relative_href(current_html, target_html)
            active_cls = " active" if target_html == current_html else ""
            extra_links.append(
                f'<a class="nav-link{active_cls}" href="{escape(href)}">{escape(p.stem)}</a>'
            )
        sections.append(
            '<div class="nav-group"><div class="nav-title">More</div>'
            + "".join(extra_links)
            + "</div>"
        )

    return "\n".join(sections)


def build_page_shell(
    doc: DocRender,
    all_md_rels: list[Path],
    target_html_rel: PurePosixPath | None = None,
) -> str:
    """Wrap rendered document content in the full static site shell."""
    effective_html = target_html_rel or doc.html_rel
    home_href = relative_href(effective_html, PurePosixPath("index.html"))
    icon_href = relative_href(effective_html, PurePosixPath("assets/icon.png"))
    sidebar_html = build_sidebar_html(effective_html, all_md_rels)

    toc_entries = flatten_toc(doc.toc_tokens)
    if toc_entries:
        toc_items = "\n".join(
            f'<a class="toc-link level-{lvl}" href="#{escape(anchor)}">{escape(name)}</a>'
            for lvl, anchor, name in toc_entries
        )
        toc_panel = (
            '<aside class="toc-panel" aria-label="On this page">'
            '<div class="toc-heading">On this page</div>'
            f"{toc_items}"
            "</aside>"
        )
    else:
        toc_panel = '<aside class="toc-panel toc-empty" aria-hidden="true"></aside>'

    source_blob_url = f"{GITHUB_BLOB_BASE}/{doc.md_rel.as_posix()}"
    page_title = (
        "PortalForge · Android Captive Portal Console"
        if doc.md_rel.as_posix() == "README.md"
        else f"{doc.title} · PortalForge"
    )

    return f"""<!DOCTYPE html>
<html lang="en" data-theme="dark">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>{escape(page_title)}</title>
  <meta name="description" content="PortalForge dual-mode Android captive portal hotspot documentation — Rooted Open Captive Gateway and Non-Rooted Local Hotspot + Proxy." />
  <link rel="icon" type="image/png" href="{escape(icon_href)}" />
  <style>
    :root {{
      --bg: #0b0e14;
      --bg-elevated: #121722;
      --bg-card: #161c29;
      --border: #252e42;
      --text: #e6ebf5;
      --text-muted: #98a4be;
      --accent: #78d8ba;
      --accent-2: #b6a3f5;
      --code-bg: #0f141e;
      --link: #78d8ba;
      --shadow: 0 12px 32px rgba(0, 0, 0, 0.35);
    }}
    html[data-theme="light"] {{
      --bg: #f6f8fc;
      --bg-elevated: #ffffff;
      --bg-card: #ffffff;
      --border: #dbe2ef;
      --text: #161d2b;
      --text-muted: #54617a;
      --accent: #0c8f6b;
      --accent-2: #6246ea;
      --code-bg: #eef2f9;
      --link: #0b7a5c;
      --shadow: 0 8px 24px rgba(15, 23, 42, 0.08);
    }}
    * {{ box-sizing: border-box; }}
    html {{ scroll-behavior: smooth; }}
    body {{
      margin: 0;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, Helvetica, Arial, sans-serif;
      background: var(--bg);
      color: var(--text);
      line-height: 1.65;
    }}
    a {{ color: var(--link); text-decoration: none; }}
    a:hover {{ text-decoration: underline; }}
    .topbar {{
      position: sticky;
      top: 0;
      z-index: 40;
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 1rem;
      padding: 0.75rem 1.25rem;
      background: rgba(11, 14, 20, 0.88);
      backdrop-filter: blur(12px);
      border-bottom: 1px solid var(--border);
    }}
    html[data-theme="light"] .topbar {{
      background: rgba(255, 255, 255, 0.9);
    }}
    .brand {{
      display: flex;
      align-items: center;
      gap: 0.65rem;
      font-weight: 700;
      font-size: 1.05rem;
      color: var(--text);
    }}
    .brand img {{
      width: 30px;
      height: 30px;
      border-radius: 8px;
    }}
    .top-actions {{
      display: flex;
      align-items: center;
      gap: 0.65rem;
      flex-wrap: wrap;
    }}
    .pill-btn {{
      display: inline-flex;
      align-items: center;
      gap: 0.4rem;
      padding: 0.42rem 0.8rem;
      border-radius: 999px;
      border: 1px solid var(--border);
      background: var(--bg-card);
      color: var(--text);
      font-size: 0.84rem;
      cursor: pointer;
      text-decoration: none;
    }}
    .pill-btn:hover {{
      border-color: var(--accent);
      text-decoration: none;
    }}
    .menu-toggle {{
      display: none;
    }}
    .layout {{
      max-width: 1440px;
      margin: 0 auto;
      display: grid;
      grid-template-columns: 260px minmax(0, 1fr) 230px;
      gap: 1.5rem;
      padding: 1.5rem 1.25rem 3rem;
    }}
    .sidebar {{
      position: sticky;
      top: 72px;
      align-self: start;
      max-height: calc(100vh - 92px);
      overflow-y: auto;
      padding: 1rem;
      background: var(--bg-elevated);
      border: 1px solid var(--border);
      border-radius: 14px;
    }}
    .nav-group {{ margin-bottom: 1.15rem; }}
    .nav-title {{
      font-size: 0.72rem;
      text-transform: uppercase;
      letter-spacing: 0.08em;
      color: var(--text-muted);
      margin-bottom: 0.4rem;
      padding-left: 0.5rem;
      font-weight: 700;
    }}
    .nav-link {{
      display: block;
      padding: 0.42rem 0.65rem;
      border-radius: 8px;
      color: var(--text-muted);
      font-size: 0.9rem;
      margin-bottom: 0.15rem;
    }}
    .nav-link:hover {{
      background: var(--bg-card);
      color: var(--text);
      text-decoration: none;
    }}
    .nav-link.active {{
      background: rgba(120, 216, 186, 0.14);
      color: var(--accent);
      font-weight: 600;
    }}
    .content-card {{
      background: var(--bg-elevated);
      border: 1px solid var(--border);
      border-radius: 16px;
      padding: 2rem 2.25rem;
      box-shadow: var(--shadow);
      min-width: 0;
    }}
    .doc-meta {{
      display: flex;
      align-items: center;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 0.5rem;
      font-size: 0.82rem;
      color: var(--text-muted);
      padding-bottom: 0.9rem;
      margin-bottom: 1.5rem;
      border-bottom: 1px solid var(--border);
    }}
    article h1, article h2, article h3, article h4 {{
      line-height: 1.3;
      scroll-margin-top: 84px;
      margin-top: 1.8rem;
    }}
    article h1 {{ font-size: 2rem; }}
    article h2 {{
      font-size: 1.45rem;
      padding-bottom: 0.35rem;
      border-bottom: 1px solid var(--border);
    }}
    article h3 {{ font-size: 1.15rem; color: var(--accent-2); }}
    article img {{
      max-width: 100%;
      height: auto;
      border-radius: 10px;
    }}
    article pre {{
      background: var(--code-bg);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 0.95rem 1.1rem;
      overflow-x: auto;
      font-size: 0.87rem;
      line-height: 1.5;
    }}
    article code {{
      font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
      font-size: 0.88em;
      background: var(--code-bg);
      padding: 0.15em 0.38em;
      border-radius: 5px;
    }}
    article pre code {{
      background: transparent;
      padding: 0;
    }}
    article table {{
      width: 100%;
      border-collapse: collapse;
      margin: 1.25rem 0;
      display: block;
      overflow-x: auto;
    }}
    article th, article td {{
      border: 1px solid var(--border);
      padding: 0.6rem 0.85rem;
      text-align: left;
      vertical-align: top;
    }}
    article th {{
      background: var(--bg-card);
      font-weight: 600;
    }}
    article blockquote {{
      margin: 1rem 0;
      padding: 0.65rem 1rem;
      border-left: 4px solid var(--accent);
      background: var(--bg-card);
      border-radius: 0 8px 8px 0;
      color: var(--text-muted);
    }}
    .mermaid-card {{
      background: var(--bg-card);
      border: 1px solid var(--border);
      border-radius: 12px;
      padding: 1rem;
      margin: 1.25rem 0;
      overflow-x: auto;
      text-align: center;
    }}
    .mermaid-card pre.mermaid {{
      background: transparent;
      border: none;
      margin: 0;
      padding: 0;
    }}
    .toc-panel {{
      position: sticky;
      top: 72px;
      align-self: start;
      max-height: calc(100vh - 92px);
      overflow-y: auto;
      padding: 1rem;
      background: var(--bg-elevated);
      border: 1px solid var(--border);
      border-radius: 14px;
      font-size: 0.84rem;
    }}
    .toc-empty {{ display: none; }}
    .toc-heading {{
      font-size: 0.72rem;
      text-transform: uppercase;
      letter-spacing: 0.08em;
      color: var(--text-muted);
      font-weight: 700;
      margin-bottom: 0.6rem;
    }}
    .toc-link {{
      display: block;
      color: var(--text-muted);
      padding: 0.24rem 0;
    }}
    .toc-link.level-3 {{
      padding-left: 0.85rem;
      font-size: 0.8rem;
    }}
    .site-footer {{
      margin-top: 2.5rem;
      padding-top: 1.25rem;
      border-top: 1px solid var(--border);
      display: flex;
      align-items: center;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 1rem;
      font-size: 0.86rem;
      color: var(--text-muted);
    }}
    .owner-sig {{
      display: flex;
      align-items: center;
      gap: 0.75rem;
    }}
    .owner-sig img {{
      width: 40px;
      height: 40px;
      border-radius: 50%;
      border: 2px solid var(--accent);
    }}
    @media (max-width: 1120px) {{
      .layout {{ grid-template-columns: 240px minmax(0, 1fr); }}
      .toc-panel {{ display: none; }}
    }}
    @media (max-width: 820px) {{
      .menu-toggle {{ display: inline-flex; }}
      .layout {{ grid-template-columns: minmax(0, 1fr); padding: 1rem 0.75rem 2.5rem; }}
      .sidebar {{ display: none; position: static; max-height: none; }}
      .sidebar.open {{ display: block; }}
      .content-card {{ padding: 1.25rem 1.1rem; }}
    }}
  </style>
</head>
<body>
  <header class="topbar">
    <a class="brand" href="{escape(home_href)}">
      <img src="{escape(icon_href)}" alt="PortalForge Icon" />
      <span>PortalForge Docs</span>
    </a>
    <div class="top-actions">
      <button class="pill-btn menu-toggle" type="button" onclick="document.querySelector('.sidebar').classList.toggle('open')">Menu</button>
      <a class="pill-btn" href="{escape(GITHUB_REPO_URL)}">GitHub</a>
      <a class="pill-btn" href="{escape(GITHUB_REPO_URL)}/releases/latest">Releases</a>
      <button class="pill-btn" type="button" id="themeBtn">Theme</button>
    </div>
  </header>

  <main class="layout">
    <nav class="sidebar" aria-label="Documentation Navigation">
      {sidebar_html}
    </nav>

    <section class="content-card">
      <div class="doc-meta">
        <span>Source: <code>{escape(doc.md_rel.as_posix())}</code></span>
        <a href="{escape(source_blob_url)}">View source on GitHub ↗</a>
      </div>
      <article>
        {doc.body_html}
      </article>
      <footer class="site-footer">
        <div class="owner-sig">
          <img src="{escape(OWNER_AVATAR_URL)}" alt="Aditya Chaudhari" />
          <div>
            <div>Crafted &amp; Maintained by <strong><a href="https://github.com/{REPO_OWNER}">Aditya Chaudhari (@{REPO_OWNER})</a></strong></div>
            <div>PortalForge · Dual-Mode Android Captive Portal Network</div>
          </div>
        </div>
        <div><a href="{escape(GITHUB_REPO_URL)}/blob/{DEFAULT_BRANCH}/LICENSE">MIT License</a></div>
      </footer>
    </section>

    {toc_panel}
  </main>

  <script>
    (function() {{
      const root = document.documentElement;
      const saved = localStorage.getItem('pf-theme');
      if (saved === 'light' || saved === 'dark') root.setAttribute('data-theme', saved);
      document.getElementById('themeBtn').addEventListener('click', function() {{
        const next = root.getAttribute('data-theme') === 'light' ? 'dark' : 'light';
        root.setAttribute('data-theme', next);
        localStorage.setItem('pf-theme', next);
      }});
    }})();
  </script>
  <script type="module">
    import mermaid from 'https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.esm.min.mjs';
    mermaid.initialize({{
      startOnLoad: true,
      theme: document.documentElement.getAttribute('data-theme') === 'light' ? 'default' : 'dark'
    }});
  </script>
</body>
</html>
"""


class SiteHtmlInspector(HTMLParser):
    """Collect element IDs and outbound href/src links from generated HTML."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.ids: set[str] = set()
        self.refs: list[tuple[str, str]] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        attr_map = dict(attrs)
        elem_id = attr_map.get("id")
        if elem_id:
            self.ids.add(elem_id)
        for attr in ("href", "src"):
            val = attr_map.get(attr)
            if val is not None:
                self.refs.append((f"{tag}.{attr}", val.strip()))


def verify_built_site(site_dir: Path, expected_md_rels: list[Path]) -> list[str]:
    """Validate every generated HTML file, local link, asset, and `#fragment`."""
    errors: list[str] = []
    html_files = sorted(site_dir.rglob("*.html"))
    if not (site_dir / "index.html").is_file():
        errors.append("Missing _site/index.html")

    for md_rel in expected_md_rels:
        expected_html = site_dir / output_rel_for_md(md_rel).as_posix()
        if not expected_html.is_file():
            errors.append(f"Markdown file {md_rel} was not rendered to {expected_html}")

    parsed_docs: dict[Path, SiteHtmlInspector] = {}
    for html_file in html_files:
        inspector = SiteHtmlInspector()
        inspector.feed(html_file.read_text(encoding="utf-8"))
        parsed_docs[html_file.resolve()] = inspector

    for html_file, inspector in parsed_docs.items():
        rel_display = html_file.relative_to(site_dir.resolve())
        for kind, raw_ref in inspector.refs:
            if not raw_ref:
                continue
            parsed = urlparse(raw_ref)
            if parsed.scheme in {"http", "https", "mailto", "tel", "data", "javascript"}:
                continue
            if raw_ref.startswith("//"):
                continue

            if parsed.path.lower().endswith(".md"):
                errors.append(f"{rel_display}: unrewritten markdown reference ({kind}={raw_ref})")
                continue

            if not parsed.path:
                target_file = html_file
            else:
                decoded_path = unquote(parsed.path)
                target_file = (html_file.parent / decoded_path).resolve()

            try:
                target_file.relative_to(site_dir.resolve())
            except ValueError:
                errors.append(f"{rel_display}: local reference escapes site root ({raw_ref})")
                continue

            if not target_file.is_file():
                errors.append(f"{rel_display}: missing target for {kind}={raw_ref}")
                continue

            if parsed.fragment and target_file.suffix.lower() == ".html":
                target_inspector = parsed_docs.get(target_file)
                if target_inspector is None:
                    errors.append(f"{rel_display}: unreadable HTML target {target_file}")
                elif parsed.fragment not in target_inspector.ids:
                    errors.append(
                        f"{rel_display}: broken anchor '#{parsed.fragment}' in {target_file.relative_to(site_dir.resolve())}"
                    )

    return errors


def build_site(repo_root: Path, out_dir: Path) -> list[Path]:
    """Build all static HTML documentation pages and copy visual assets."""
    if out_dir.exists():
        shutil.rmtree(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / ".nojekyll").write_text("", encoding="utf-8")

    copied_prefixes: list[str] = []
    for asset_rel in ASSET_DIRS:
        src = repo_root / asset_rel
        if src.is_dir():
            dst = out_dir / asset_rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copytree(src, dst)
            copied_prefixes.append(asset_rel)

    md_rels = discover_markdown_files(repo_root)
    md_set = {p.as_posix() for p in md_rels}

    for md_rel in md_rels:
        rendered = render_markdown_doc(
            md_rel, repo_root, md_set, tuple(copied_prefixes)
        )
        out_path = out_dir / rendered.html_rel.as_posix()
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(build_page_shell(rendered, md_rels), encoding="utf-8")

        if md_rel.as_posix() == "README.md":
            readme_alias = PurePosixPath("README.html")
            (out_dir / "README.html").write_text(
                build_page_shell(rendered, md_rels, target_html_rel=readme_alias),
                encoding="utf-8",
            )

    return md_rels


def main() -> int:
    parser = argparse.ArgumentParser(description="Build PortalForge static docs site.")
    parser.add_argument(
        "--root",
        default=str(Path(__file__).resolve().parent.parent),
        help="Repository root directory",
    )
    parser.add_argument(
        "--out",
        default="_site",
        help="Output directory relative to --root or absolute path",
    )
    parser.add_argument(
        "--check",
        action="store_true",
        help="Verify every rendered page, local link, asset, and fragment anchor",
    )
    args = parser.parse_args()

    repo_root = Path(args.root).resolve()
    out_arg = Path(args.out)
    out_dir = out_arg if out_arg.is_absolute() else (repo_root / out_arg)

    md_rels = build_site(repo_root, out_dir)
    print(f"Rendered {len(md_rels)} Markdown documents into {out_dir}")

    if args.check:
        errors = verify_built_site(out_dir, md_rels)
        if errors:
            sys.stderr.write("Site verification failed:\n")
            for err in errors:
                sys.stderr.write(f"  - {err}\n")
            return 1
        print(f"Verified all pages, assets, links, and anchors in {out_dir}: OK")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
