#!/usr/bin/env python3
"""Build an offline, clickable guide from static Paper JSX and action manifests.

Only literal JSX is accepted. Exported JavaScript is never executed. The guide
simulates navigation and choice states; it has no application backend.
"""

from __future__ import annotations

import argparse
import ast
import base64
import html
import json
import re
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
UNITLESS = set("animationIterationCount aspectRatio borderImageOutset borderImageSlice borderImageWidth boxFlex boxFlexGroup boxOrdinalGroup columnCount columns fillOpacity flex flexGrow flexPositive flexShrink flexNegative flexOrder fontWeight gridArea gridColumn gridColumnEnd gridColumnSpan gridColumnStart gridRow gridRowEnd gridRowSpan gridRowStart lineClamp lineHeight opacity order orphans scale stopOpacity strokeDasharray strokeDashoffset strokeMiterlimit strokeOpacity strokeWidth tabSize widows zIndex zoom WebkitLineClamp".split())
SVG_CASE = set("viewBox preserveAspectRatio gradientUnits gradientTransform patternUnits patternContentUnits patternTransform markerWidth markerHeight markerUnits refX refY textLength lengthAdjust filterUnits primitiveUnits baseFrequency numOctaves stitchTiles targetX targetY stdDeviation edgeMode kernelMatrix kernelUnitLength preserveAlpha externalResourcesRequired pathLength attributeName attributeType calcMode keyTimes keySplines repeatCount repeatDur startOffset".split())
VOID = set("area base br col embed hr img input link meta param source track wbr".split())
FORBIDDEN = {"script", "iframe", "object", "embed", "link", "meta", "base"}


class SourceError(ValueError):
    pass


class Literal:
    """Small, rejecting parser for the literals used by Paper's style exports."""

    def __init__(self, source: str):
        self.s = source
        self.i = 0

    def ws(self):
        while self.i < len(self.s):
            if self.s[self.i].isspace():
                self.i += 1
            elif self.s.startswith("/*", self.i):
                end = self.s.find("*/", self.i + 2)
                if end < 0:
                    raise SourceError("Unclosed comment")
                self.i = end + 2
            elif self.s.startswith("//", self.i):
                end = self.s.find("\n", self.i + 2)
                self.i = len(self.s) if end < 0 else end + 1
            else:
                break

    def string(self):
        start = self.i
        quote = self.s[self.i]
        self.i += 1
        while self.i < len(self.s):
            if self.s[self.i] == "\\":
                self.i += 2
            elif self.s[self.i] == quote:
                self.i += 1
                token = self.s[start:self.i]
                try:
                    return json.loads(token) if quote == '"' else ast.literal_eval(token)
                except (ValueError, SyntaxError) as exc:
                    raise SourceError(f"Invalid literal string: {token[:60]}") from exc
            else:
                self.i += 1
        raise SourceError("Unclosed string")

    def value(self):
        self.ws()
        if self.i >= len(self.s):
            raise SourceError("Missing literal")
        ch = self.s[self.i]
        if ch in "\"'":
            return self.string()
        if ch == "{":
            self.i += 1
            result = {}
            self.ws()
            while self.i < len(self.s) and self.s[self.i] != "}":
                if self.s[self.i] in "\"'":
                    key = self.string()
                else:
                    match = re.match(r"[A-Za-z_$][\w$]*", self.s[self.i:])
                    if not match:
                        raise SourceError("Only literal object keys are supported")
                    key = match.group()
                    self.i += len(key)
                self.ws()
                if self.i >= len(self.s) or self.s[self.i] != ":":
                    raise SourceError(f"Missing ':' after {key}")
                self.i += 1
                result[key] = self.value()
                self.ws()
                if self.s[self.i:self.i + 1] == ",":
                    self.i += 1
                    self.ws()
                elif self.s[self.i:self.i + 1] != "}":
                    raise SourceError("Missing object separator")
            if self.s[self.i:self.i + 1] != "}":
                raise SourceError("Unclosed object")
            self.i += 1
            return result
        if ch == "[":
            self.i += 1
            result = []
            self.ws()
            while self.i < len(self.s) and self.s[self.i] != "]":
                result.append(self.value())
                self.ws()
                if self.s[self.i:self.i + 1] == ",":
                    self.i += 1
                    self.ws()
                elif self.s[self.i:self.i + 1] != "]":
                    raise SourceError("Missing array separator")
            if self.s[self.i:self.i + 1] != "]":
                raise SourceError("Unclosed array")
            self.i += 1
            return result
        match = re.match(r"-?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?", self.s[self.i:])
        if match:
            self.i += len(match.group())
            number = float(match.group())
            return int(number) if number.is_integer() else number
        for name, value in (("true", True), ("false", False), ("null", None), ("undefined", None)):
            if self.s.startswith(name, self.i):
                self.i += len(name)
                return value
        raise SourceError(f"Dynamic JavaScript is unsupported: {self.s[self.i:self.i + 70]}")

    def parse(self):
        value = self.value()
        self.ws()
        if self.i != len(self.s):
            raise SourceError(f"Trailing expression: {self.s[self.i:self.i + 60]}")
        return value


def css_name(name: str) -> str:
    if name.startswith("--"):
        return name
    result = re.sub(r"[A-Z]", lambda m: "-" + m.group().lower(), name)
    return "-" + result if result.startswith("ms-") else result


def css_text(value) -> str:
    if not isinstance(value, dict):
        raise SourceError("style must be a literal object")
    parts = []
    for key, item in value.items():
        if item is None or isinstance(item, bool):
            continue
        if isinstance(item, (dict, list)):
            raise SourceError(f"Unsupported CSS value: {key}")
        if isinstance(item, (int, float)):
            item = str(item) + ("px" if item != 0 and key not in UNITLESS and not key.startswith("--") else "")
        item = str(item)
        if re.search(r"url\(\s*['\"]?(?:https?:|blob:|file:)", item, re.I):
            raise SourceError(f"Copy the external fill into a formal asset before export: {key}")
        if "expression(" in item.lower() or "javascript:" in item.lower():
            raise SourceError("Executable CSS is unsupported")
        parts.append(f"{css_name(key)}:{item}")
    return ";".join(parts)


class JSX:
    def __init__(self, source: str):
        source = re.sub(r"^\s*```(?:jsx|tsx|javascript|js)?\s*\n?|\n?```\s*$", "", source)
        match = re.search(r"<(?:[a-zA-Z][\w:-]*\b|>)", source)
        if not match:
            raise SourceError("No JSX element found")
        self.s = source
        self.i = match.start()
        self.ids = set()

    def ws(self):
        while self.i < len(self.s) and self.s[self.i].isspace():
            self.i += 1

    def name(self):
        match = re.match(r"[A-Za-z_:][\w:.-]*", self.s[self.i:])
        if not match:
            raise SourceError(f"Invalid JSX name near {self.s[self.i:self.i + 40]}")
        self.i += len(match.group())
        return match.group()

    def braces(self):
        assert self.s[self.i] == "{"
        start = self.i + 1
        self.i += 1
        depth = 1
        while self.i < len(self.s):
            ch = self.s[self.i]
            if ch in "\"'`":
                quote = ch
                self.i += 1
                while self.i < len(self.s):
                    if self.s[self.i] == "\\":
                        self.i += 2
                    elif self.s[self.i] == quote:
                        self.i += 1
                        break
                    else:
                        self.i += 1
                continue
            if self.s.startswith("/*", self.i):
                end = self.s.find("*/", self.i + 2)
                if end < 0:
                    raise SourceError("Unclosed JSX comment")
                self.i = end + 2
                continue
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    value = self.s[start:self.i]
                    self.i += 1
                    return value
            self.i += 1
        raise SourceError("Unclosed JSX expression")

    def attribute(self):
        self.ws()
        if self.s[self.i] == "{":
            return Literal(self.braces()).parse()
        if self.s[self.i] in "\"'":
            quote = self.s[self.i]
            self.i += 1
            end = self.s.find(quote, self.i)
            if end < 0:
                raise SourceError("Unclosed JSX attribute")
            value = html.unescape(self.s[self.i:end])
            self.i = end + 1
            return value
        raise SourceError("Expected a quoted or literal JSX attribute")

    def element(self):
        assert self.s[self.i] == "<"
        self.i += 1
        fragment = self.s[self.i:self.i + 1] == ">"
        tag = "" if fragment else self.name()
        if tag and (tag[0].isupper() or tag.lower() in FORBIDDEN):
            raise SourceError(f"Unsupported element: {tag}")
        attrs = []
        if not fragment:
            while True:
                self.ws()
                if self.s.startswith("/>", self.i) or self.s[self.i:self.i + 1] == ">":
                    break
                name = self.name()
                if name.lower().startswith("on") or name in {"dangerouslySetInnerHTML", "ref"}:
                    raise SourceError(f"Executable attribute is unsupported: {name}")
                self.ws()
                value = True
                if self.s[self.i:self.i + 1] == "=":
                    self.i += 1
                    value = self.attribute()
                if value is None or value is False or name == "key":
                    continue
                if name == "style":
                    value = css_text(value)
                elif isinstance(value, (dict, list)):
                    raise SourceError(f"Unsupported attribute: {name}")
                if name == "id":
                    if str(value) in self.ids:
                        raise SourceError(f"Duplicate Paper id: {value}")
                    self.ids.add(str(value))
                name = {"className": "class", "htmlFor": "for", "tabIndex": "tabindex", "xlinkHref": "xlink:href", "xmlSpace": "xml:space", "xmlnsXlink": "xmlns:xlink", "defaultValue": "value", "defaultChecked": "checked", "spellCheck": "spellcheck", "readOnly": "readonly", "autoFocus": "autofocus"}.get(name, name)
                if name not in SVG_CASE and not name.startswith(("data-", "aria-")):
                    name = css_name(name)
                if name in {"href", "src", "xlink:href"} and re.match(r"(?:javascript|vbscript|https?|blob|file):", str(value), re.I):
                    raise SourceError(f"External or executable URL must be resolved before export: {value}")
                attrs.append(name if value is True else f'{name}="{html.escape(str(value), quote=True)}"')
        self_closing = self.s.startswith("/>", self.i)
        self.i += 2 if self_closing else 1
        start = "" if fragment else "<" + tag + (" " + " ".join(attrs) if attrs else "") + ">"
        if self_closing or tag in VOID:
            return start + ("" if tag in VOID or fragment else f"</{tag}>")
        children = []
        while self.i < len(self.s):
            if self.s.startswith("</", self.i):
                self.i += 2
                end_tag = "" if fragment else self.name()
                self.ws()
                if end_tag != tag or self.s[self.i:self.i + 1] != ">":
                    raise SourceError(f"Mismatched JSX closing tag for {tag}")
                self.i += 1
                return start + "".join(children) + ("" if fragment else f"</{tag}>")
            if self.s[self.i] == "<":
                children.append(self.element())
            elif self.s[self.i] == "{":
                expression = self.braces().strip()
                if expression.startswith("/*") and expression.endswith("*/"):
                    continue
                value = Literal(expression).parse()
                if value is None or isinstance(value, bool):
                    continue
                if isinstance(value, (dict, list)):
                    raise SourceError("Complex JSX children are unsupported")
                children.append(html.escape(str(value)))
            else:
                end = self.i
                while end < len(self.s) and self.s[end] not in "<{":
                    end += 1
                raw = self.s[self.i:end].replace("\r", "").replace("\t", " ")
                lines = raw.split("\n")
                parts = []
                for index, line in enumerate(lines):
                    if index:
                        line = line.lstrip(" ")
                    if index != len(lines) - 1:
                        line = line.rstrip(" ")
                    if line:
                        parts.append(line)
                children.append(html.escape(html.unescape(" ".join(parts))))
                self.i = end
        raise SourceError(f"Unclosed JSX element: {tag}")

    def parse(self):
        result = self.element()
        tail = self.s[self.i:].strip()
        # A static function/export wrapper is permitted; a second JSX tree is not.
        if tail and not re.fullmatch(r"[\s);}]+", tail):
            raise SourceError(f"Unsupported code after JSX: {tail[:80]}")
        return result, self.ids


def find_jsx(value):
    if isinstance(value, str):
        value = value.strip()
        if value.startswith(("{", "[")):
            try:
                return find_jsx(json.loads(value))
            except (ValueError, TypeError):
                pass
        if re.search(r"<(?:div|svg|section|main|article|>)", value):
            return value
    if isinstance(value, dict):
        for key in ("jsx", "code", "html", "structuredContent", "content", "text"):
            if key in value:
                found = find_jsx(value[key])
                if found:
                    return found
    if isinstance(value, list):
        for item in value:
            found = find_jsx(item)
            if found:
                return found
    return None


def build(manifests: list[Path], output: Path, start: str | None, check: bool):
    screens = []
    defaults = {}
    return_targets = {"memory": "H3", "tags": "L3"}
    raw_sources = {}
    screen_ids = {}
    global_bindings = []
    paper_sources = []
    manifest_start = None
    for manifest in manifests:
        payload = json.loads(manifest.read_text(encoding="utf-8-sig"))
        if isinstance(payload, list):
            payload = {"screens": payload}
        defaults.update(payload.get("defaultState", {}))
        return_targets.update(payload.get("returnTargets", {}))
        global_bindings.extend(payload.get("bindings", []))
        manifest_start = manifest_start or payload.get("start")
        for item in payload.get("paperSources", []) + ([{k: payload[k] for k in ("fileId", "pageId", "tokenHash") if k in payload}] if "fileId" in payload else []):
            if item not in paper_sources:
                paper_sources.append(item)
        for original in payload.get("screens", []):
            screen = dict(original)
            sid = screen.get("id") or screen.get("screenId")
            if not sid or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_-]*", sid):
                raise SourceError("Each screen needs a stable ASCII id such as H1")
            if sid in raw_sources:
                raise SourceError(f"Duplicate screen id: {sid}")
            source_file = screen.pop("jsxFile", screen.pop("jsxPath", None))
            inline = screen.pop("jsx", None)
            if source_file:
                candidate = Path(source_file)
                if not candidate.is_absolute():
                    candidate = manifest.parent / candidate
                raw = candidate.read_text(encoding="utf-8-sig")
                jsx = find_jsx(raw)
            else:
                jsx = find_jsx(inline)
            if not jsx:
                raise SourceError(f"{sid}: no JSX found")
            try:
                rendered, ids = JSX(jsx).parse()
            except SourceError as exc:
                raise SourceError(f"{sid}: {exc}") from exc
            screen["id"] = sid
            screen["title"] = screen.get("title", screen.get("name", sid))
            screen["width"] = int(screen.get("width", 390))
            screen["height"] = int(screen.get("height", 844))
            if screen["width"] <= 0 or screen["height"] <= 0:
                raise SourceError(f"{sid}: screen dimensions must be positive")
            if "viewportHeight" in screen:
                screen["viewportHeight"] = int(screen["viewportHeight"])
                if screen["viewportHeight"] <= 0:
                    raise SourceError(f"{sid}: viewportHeight must be positive")
            screen["html"] = rendered
            screen["actions"] = screen.get("actions", [])
            action_ids = set()
            for action in screen["actions"]:
                if action.get("nodeId") not in ids:
                    raise SourceError(f"{sid}: action node missing from JSX: {action.get('nodeId')}")
                if action["nodeId"] in action_ids:
                    raise SourceError(f"{sid}: duplicate action node {action['nodeId']}")
                action_ids.add(action["nodeId"])
                if not action.get("label"):
                    raise SourceError(f"{sid}: action requires a visible-purpose label")
            for slider in screen.get("sliders", []):
                nodes = [slider.get(key) for key in ("touchNodeId", "nodeId", "thumbNodeId")]
                if any(node not in ids for node in nodes) or not slider.get("stateKey") or len(slider.get("values", [])) < 2:
                    raise SourceError(f"{sid}: slider requires a touch area, track, thumb, state key and values")
            for field in screen.get("fields", []):
                if field.get("nodeId") not in ids or not field.get("stateKey") or not field.get("label"):
                    raise SourceError(f"{sid}: field requires an exported node, stateKey and label")
            for binding in screen.get("bindings", []):
                if binding.get("nodeId") not in ids:
                    raise SourceError(f"{sid}: binding node missing from JSX: {binding.get('nodeId')}")
            screens.append(screen)
            raw_sources[sid] = jsx
            screen_ids[sid] = ids
    if not screens:
        raise SourceError("No screens found")
    known = {s["id"] for s in screens}
    all_ids = set().union(*screen_ids.values())
    for binding in global_bindings:
        if binding.get("nodeId") not in all_ids:
            raise SourceError(f"Global binding node missing from JSX: {binding.get('nodeId')}")
    def walk_actions(actions):
        for action in actions:
            yield action
            yield from walk_actions(action.get("choices", []))
    for screen in screens:
        screen["bindings"] = screen.get("bindings", []) + [binding for binding in global_bindings if binding["nodeId"] in screen_ids[screen["id"]]]
        for action in walk_actions(screen["actions"] + screen.get("demoTransitions", [])):
            if not action.get("label"):
                raise SourceError(f"{screen['id']}: every action or demo transition needs a label")
            targets = [action.get("target")] + list(action.get("targetByState", {}).get("cases", {}).values())
            targets += [action.get("longPressTarget"), action.get("composer", {}).get("send")]
            for target in filter(None, targets):
                if target != "back" and not target.startswith("return:") and target not in known:
                    raise SourceError(f"{screen['id']}: unknown target {target}")
    first = start or manifest_start or ("H1" if "H1" in known else screens[0]["id"])
    if first not in known:
        raise SourceError(f"Unknown start screen: {first}")
    return_targets = {k: v for k, v in return_targets.items() if v in known}
    data = {"title": "PebblePile · 叠石", "start": first, "defaultState": defaults, "returnTargets": return_targets, "paperSources": paper_sources, "screens": screens}
    if check:
        return data
    output.mkdir(parents=True, exist_ok=True)
    source_dir = output / "source"
    source_dir.mkdir(exist_ok=True)
    canonical = {"start": first, "defaultState": defaults, "returnTargets": return_targets, "paperSources": paper_sources, "screens": []}
    for screen in screens:
        sid = screen["id"]
        (source_dir / f"{sid}.jsx").write_text(raw_sources[sid] + "\n", encoding="utf-8")
        source_screen = {k: v for k, v in screen.items() if k != "html"}
        source_screen["jsxFile"] = f"{sid}.jsx"
        canonical["screens"].append(source_screen)
    (source_dir / "manifest.json").write_text(json.dumps(canonical, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    import os
    theme = Path(os.path.relpath(REPO / "assets/theme.css", output)).as_posix()
    components = Path(os.path.relpath(REPO / "assets/components.css", output)).as_posix()
    payload = json.dumps(data, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c").replace("&", "\\u0026")
    glyphs = {}
    for path in (REPO / "assets/android/res/drawable-nodpi").glob("pp_provider_*.png"):
        glyphs[path.stem.removeprefix("pp_provider_")] = "data:image/png;base64," + base64.b64encode(path.read_bytes()).decode("ascii")
    for name in ("close", "sources", "send", "voice", "connection"):
        svg = (REPO / "assets/icons" / f"{name}.svg").read_bytes()
        glyphs[name] = "data:image/svg+xml;base64," + base64.b64encode(svg).decode("ascii")
    page = TEMPLATE.replace("__THEME__", html.escape(theme, quote=True)).replace("__COMPONENTS__", html.escape(components, quote=True)).replace("__GLYPHS__", json.dumps(glyphs)).replace("__CLOSE__", glyphs["close"]).replace("__DOCUMENT__", glyphs["sources"]).replace("__DATA__", payload)
    (output / "index.html").write_text(page, encoding="utf-8")
    return data


TEMPLATE = r'''<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>PebblePile · 交互原型导览</title><link rel="stylesheet" href="__THEME__"><link rel="stylesheet" href="__COMPONENTS__">
<style>
*{box-sizing:border-box}body{margin:0;background:var(--color-bg);color:var(--color-text);font-family:var(--font-cjk),system-ui,sans-serif;font-size:var(--text-base);font-synthesis:none}
button,select{font:inherit;color:inherit}button,select{min-height:var(--container-touch);border:1px solid var(--color-border-control);border-radius:var(--radius-control);background:var(--color-bg);padding:10px var(--spacing-16)}button{cursor:pointer}button:disabled{cursor:default;opacity:.5}
button:focus-visible,select:focus-visible,[data-prototype-action]:focus-visible,[contenteditable]:focus-visible{outline:2px solid var(--color-focus,#365b44)!important;outline-offset:3px}
.prototype-slider-hit{position:relative}
.prototype-slider-hit:has(input:focus-visible){outline:2px solid var(--color-focus,#365b44);outline-offset:2px;border-radius:8px}
.prototype-slider-hit input{position:absolute;inset:0;width:100%;height:100%;margin:0;opacity:0;cursor:pointer}
.prototype-slider-track{position:relative}
.prototype-slider-track::before{content:"";position:absolute;inset:0 auto 0 0;width:var(--slider-fill,0%);border-radius:inherit;background:var(--color-primary)}
.guide-header{max-width:1180px;margin:auto;padding:24px 24px 16px}.guide-header h1{margin:0;font-size:var(--text-2xl);font-weight:var(--font-weight-medium)}.guide-header p{margin:8px 0;color:var(--color-text-secondary);line-height:1.65}
.guide-layout{max-width:1180px;margin:auto;padding:0 24px 32px;display:grid;grid-template-columns:minmax(220px,280px) minmax(0,1fr);gap:32px;align-items:start}
.guide-sidebar{display:flex;flex-direction:column;gap:12px}.guide-tools{display:flex;flex-wrap:wrap;gap:8px}.guide-sidebar select{width:100%}.guide-list{display:flex;flex-direction:column;gap:8px;margin:0;padding:0;list-style:none}.guide-list button{width:100%;text-align:left;border-color:transparent}.guide-list button[aria-current=page]{background:var(--color-primary-soft);box-shadow:var(--shadow-inset)}
.guide-detail{margin:0;line-height:1.7;color:var(--color-text-secondary)}.guide-stage{min-width:0;display:flex;flex-direction:column;align-items:center;gap:16px}.guide-current{margin:0;font-size:var(--text-lg);font-weight:var(--font-weight-medium)}.device-stage{width:min(100%,390px);position:relative;box-shadow:var(--shadow-raised);border-radius:var(--radius-card);background:var(--color-bg)}.device{position:absolute;left:0;top:0;transform-origin:top left;width:390px;height:844px;border-radius:var(--radius-card);overflow:hidden}.device>div{width:100%;height:100%}#screen-root{overflow-y:auto;overflow-x:hidden;overscroll-behavior:contain;scrollbar-width:none}#screen-root::-webkit-scrollbar{display:none}.device svg{flex-shrink:0}
[data-prototype-action]{cursor:pointer}.show-hotspots [data-prototype-action]{outline:2px dashed #365b4499;outline-offset:-2px}
[hidden]{display:none!important}.prototype-field:empty:before{content:attr(data-placeholder);color:var(--color-text-secondary);pointer-events:none}.prototype-field{min-width:1px;white-space:pre-wrap;outline:none;max-width:100%;overflow-wrap:anywhere;color:var(--color-text)!important}[data-prototype-action][aria-disabled=true]{cursor:default}.guide-transitions{display:flex;flex-direction:column;gap:8px}.guide-transitions p{margin:0;font-size:14px;color:#5e6b5d}.guide-dialog-options{display:flex;flex-direction:column;gap:8px;margin-bottom:12px}.guide-prompt{display:block;width:100%;min-height:48px;border:1px solid #788374;border-radius:16px;padding:12px 16px;margin:12px 0 20px;font:inherit;background:#f5f3eb;color:#222c24}
.guide-note{max-width:460px;margin:0;color:var(--color-text-secondary);font-size:var(--text-sm);line-height:1.6}.guide-dialog{border:0;border-radius:var(--radius-card);padding:var(--spacing-24);max-width:min(360px,calc(100vw - 32px));background:var(--color-bg);box-shadow:var(--shadow-overlay)}.guide-dialog::backdrop{background:#222c2452}.guide-dialog h2{font-size:var(--text-xl);font-weight:var(--font-weight-medium);margin:0 0 16px}.guide-dialog p{line-height:1.7;margin:0 0 20px;white-space:pre-line}.guide-dialog button{width:100%}.sr-only{position:absolute;width:1px;height:1px;padding:0;overflow:hidden;clip:rect(0,0,0,0);white-space:nowrap;border:0}
@media(max-width:760px){.guide-header{padding:16px}.guide-layout{grid-template-columns:1fr;padding:0 16px 24px;gap:20px}.guide-list{display:none}.guide-sidebar{gap:8px}.guide-detail{font-size:14px}.guide-tools button{flex:1}.guide-stage{gap:12px}.guide-note{font-size:12px}}
@media(prefers-reduced-motion:reduce){*{scroll-behavior:auto!important}}
.device svg [stroke]:not([stroke="none"]){stroke:light-dark(var(--pp-path-ink,currentColor),var(--color-dark-primary))}
.welcome-space{overflow-y:auto;min-height:0}.welcome-space.compact{padding-block:8px!important;gap:8px!important}
.welcome-space.compact .welcome-date,.welcome-space.compact .welcome-heading> :first-child{display:none}
.welcome-space.compact .welcome-heading{order:1;justify-content:flex-end;min-height:48px!important}
.editor-box{display:flex!important;flex-direction:column!important;align-items:stretch!important;gap:0!important;height:auto!important;min-height:64px!important}
.editor-row{display:flex;gap:8px;align-items:flex-end;min-height:48px;width:100%}
.note-editor{flex:1;align-self:center;min-width:0;padding:0;border:0;background:transparent;color:var(--color-text);font:inherit;font-family:var(--font-cjk);font-size:16px;line-height:26px;resize:none;overflow-y:auto;box-sizing:border-box}
.note-editor:focus-visible{outline:0}.device.keyboard-nav .editor-box:has(.note-editor:focus){outline:2px solid var(--color-focus);outline-offset:3px}
.note-files{display:flex;gap:8px;overflow-x:auto;padding:4px;max-width:100%}.draft-files .note-files{padding:4px 8px 0}.note-file{position:relative;flex:none}
.note-file>button:first-child{display:flex;flex-direction:column;align-items:flex-start;justify-content:space-between;gap:4px;width:132px;min-height:76px;padding:8px;border:0;border-radius:12px;overflow:hidden;background:var(--color-surface-muted);color:var(--color-text);font:inherit;cursor:pointer}
.note-file>button.has-image{width:104px;padding:0;gap:0}.note-file>button.has-image span{padding:4px 8px}
.note-file span{max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.note-file img{height:56px;width:100%;object-fit:cover}
.note-file .remove-file{position:absolute;top:0;right:0;width:48px;height:48px;padding:0;border:0;background:transparent;cursor:pointer}
.remove-file::before,.remove-file::after{position:absolute;top:2px;right:2px;width:28px;height:28px;content:''}
.remove-file::before{border-radius:50%;background:var(--color-dark-surface)}.remove-file::after{mask:url(__CLOSE__) center/18px no-repeat;background:var(--color-dark-primary)}
.provider-icon,.composer-glyph,.doc-glyph{display:inline-block;flex:none;width:24px;height:24px;background:var(--color-primary);mask:var(--glyph) center/contain no-repeat}.doc-glyph{--glyph:url(__DOCUMENT__)}
.file-preview{max-width:100%;max-height:60vh;object-fit:contain}
[contenteditable][data-placeholder]:empty:before{content:attr(data-placeholder);color:var(--color-text-secondary);pointer-events:none}
</style></head><body class="pebblepile-theme">
<header class="guide-header"><h1><span class="pp-latin">PebblePile</span> · 叠石交互原型</h1><p>跟随首页、记录库和记忆纠正流程，或选择任意样张查看。操作只模拟界面状态。</p></header>
<main class="guide-layout"><aside class="guide-sidebar" aria-label="原型导览"><label for="screen-select">选择样张</label><select id="screen-select"></select><div class="guide-tools"><button id="guide-back" type="button">返回</button><button id="guide-reset" type="button">重新开始</button><button id="guide-hotspots" type="button" aria-pressed="false">可点区域</button></div><p id="guide-description" class="guide-detail"></p><div id="guide-transitions" class="guide-transitions"></div><ul id="screen-list" class="guide-list"></ul></aside>
<section class="guide-stage" aria-label="手机原型"><h2 id="screen-title" class="guide-current" tabindex="-1"></h2><div id="device-stage" class="device-stage"><div id="device" class="device"><div id="screen-root"></div></div></div><p class="guide-note">示例使用虚构笔记。导览在本机模拟操作，重新开始会恢复样例。</p></section></main>
<div id="announcer" class="sr-only" role="status" aria-live="polite"></div><dialog id="guide-dialog" class="guide-dialog" aria-labelledby="dialog-title"><h2 id="dialog-title">演示说明</h2><p id="dialog-message"></p><label id="prompt-label" for="dialog-input" hidden>标签名称</label><input id="dialog-input" class="guide-prompt" type="text" maxlength="64" hidden><div id="dialog-options" class="guide-dialog-options"></div><button id="dialog-close" type="button">知道了</button></dialog>
<script id="prototype-data" type="application/json">__DATA__</script>
<script>
(()=>{'use strict';
const data=JSON.parse(document.getElementById('prototype-data').textContent), screens=new Map(data.screens.map(s=>[s.id,s]));
const root=document.getElementById('screen-root'),stage=document.getElementById('device-stage'),device=document.getElementById('device'),picker=document.getElementById('screen-select'),title=document.getElementById('screen-title'),description=document.getElementById('guide-description'),backButton=document.getElementById('guide-back'),dialog=document.getElementById('guide-dialog');
let state={...data.defaultState},returns={},trail=[],current=data.start,dialogFocus=null,bindingBases=new Map(),actionBases=new Map(),choiceBases=new Map(),fontBases=[],rootBase=null,scrollPositions={},position=0,pendingFocus=null,pendingMessage=null;
const byId=id=>root.querySelector('#'+CSS.escape(id));
document.addEventListener('keydown',event=>{if(event.key==='Tab')device.classList.add('keyboard-nav')},true);
document.addEventListener('pointerdown',()=>device.classList.remove('keyboard-nav'),true);
const fileDrafts=new Map(),emptyFiles=[],glyphs=__GLYPHS__;
function draftOwner(){return current==='NHome'||current==='NDraft'?null:activeConversation}
function draftFiles(){return fileDrafts.get(draftOwner())||emptyFiles}
const sampleConversation=()=>({title:data.defaultState.title,turns:[data.defaultState.note]});
let conversations=data.defaultState.hasNote?[sampleConversation()]:[], activeConversation=null, activeTurn=0;
function openConversation(conversation,index=conversation.turns.length-1){
 activeConversation=conversation;activeTurn=index;
 Object.assign(state,{title:conversation.title,note:conversation.turns[index],editNote:conversation.turns[index],hasNote:true});
}
function copyNote(value){
 if(!navigator.clipboard){message('请在浏览器中允许访问剪贴板。','复制原文');return}
 navigator.clipboard.writeText(value).then(()=>announce('已复制原文'),()=>message('请在浏览器中允许访问剪贴板。','复制原文'));
}
function onHold(el,action){
 let timer,held=false;const stop=()=>clearTimeout(timer),open=()=>{stop();held=true;action()};
 el.addEventListener('pointerdown',e=>{held=false;if(e.button===0)timer=setTimeout(open,500)});
 for(const name of ['pointerup','pointerleave','pointercancel'])el.addEventListener(name,stop);
 el.addEventListener('click',e=>{if(held){e.preventDefault();e.stopImmediatePropagation()}},true);
 el.addEventListener('contextmenu',e=>{e.preventDefault();open()});
 el.addEventListener('keydown',e=>{if(e.key==='ContextMenu'||(e.shiftKey&&e.key==='F10')){e.preventDefault();open()}});
}
function clearIds(el){el.removeAttribute('id');for(const node of el.querySelectorAll('[id]'))node.removeAttribute('id')}
function toggleNoteMemory(row,source){
 const detail=row.nextElementSibling, expanded=detail?.dataset.memorySource!==undefined;
 row.setAttribute('aria-expanded',String(!expanded));
 row.setAttribute('aria-label',expanded?'展开记忆依据':'收起记忆依据');
 if(expanded){detail.remove();return}
 const quote=document.createElement('p');
 quote.dataset.memorySource='';
 quote.textContent='来源 · '+source;
 quote.style.cssText='margin:0;color:var(--color-text-secondary);font-size:14px;line-height:20px';
 row.after(quote);
}
function fileStrip(files,onRemove){
 const strip=document.createElement('div');strip.className='note-files';
 for(const file of files){
  const item=document.createElement('div'),open=document.createElement('button');
  item.className='note-file';open.type='button';open.title=open.ariaLabel='预览 '+file.name;
  const image=/^image\/(png|jpeg|gif|bmp|webp|avif)$/i.test(file.type);
  if(image){open.classList.add('has-image');const thumb=new Image();thumb.src=file.url;thumb.alt='';open.append(thumb)}
  else {const glyph=document.createElement('i');glyph.className='doc-glyph';open.append(glyph)}
  const name=document.createElement('span');name.textContent=file.name;open.append(name);
  open.onclick=event=>{
   event.stopPropagation();openDialog('',file.name);
   const panel=document.getElementById('dialog-options');
   if(image){const preview=new Image();preview.className='file-preview';preview.src=file.url;preview.alt=file.name;panel.append(preview)}
   const link=document.createElement('a');link.href=file.url;
   if(file.type==='application/pdf'){link.target='_blank';link.rel='noopener';link.textContent='打开 PDF'}
   else {link.download=file.name;link.textContent='保存文件'}
   panel.append(link);
  };
  item.append(open);
  if(onRemove){const remove=document.createElement('button');remove.type='button';remove.className='remove-file';
   remove.ariaLabel='移除 '+file.name;remove.onclick=event=>{event.stopPropagation();onRemove(file)};item.append(remove)}
  strip.append(item);
 }
 return strip;
}
function mountComposer(s,field){
 const old=byId(field.nodeId),row=old.parentElement,box=s.sampleFileNode?row.parentElement:row;
 if(s.sampleFileNode){byId(s.sampleFileNode)?.remove();if(!render.seededDraft){
   const sample=new File(['看完第二章，想回头对照书里的两个例子。'],s.sampleDraftFile,{type:'text/plain;charset=utf-8'});
   fileDrafts.set(null,[...draftFiles(),{name:sample.name,type:sample.type,url:URL.createObjectURL(sample)}]);render.seededDraft=true;
 }}
 let editorRow=row;
 if(box===row){editorRow=document.createElement('div');while(row.firstChild)editorRow.append(row.firstChild);row.append(editorRow)}
 box.classList.add('editor-box');editorRow.classList.add('editor-row');
 const textarea=document.createElement('textarea');textarea.id=old.id;textarea.rows=1;textarea.className='note-editor';
 textarea.placeholder=field.placeholder;textarea.setAttribute('aria-label',field.label);textarea.value=String(state[field.stateKey]||'');old.replaceWith(textarea);
 textarea.addEventListener('input',()=>{state[field.stateKey]=textarea.value;refreshState()});
 const holder=document.createElement('div');holder.className='draft-files';box.prepend(holder);
}
function refreshComposer(s,field){
 const editor=byId(field.nodeId);if(editor.tagName!=='TEXTAREA')return;
 const value=String(state[field.stateKey]||'');if(editor.value!==value)editor.value=value;
 const line=parseFloat(getComputedStyle(editor).lineHeight)||26;
 editor.style.height='0px';editor.style.height=Math.min(Math.max(line,editor.scrollHeight),line*5)+'px';
 const holder=editor.closest('.editor-box').querySelector('.draft-files'),files=draftFiles();
 if(holder.files!==files){holder.files=files;holder.replaceChildren();if(files.length)holder.append(fileStrip(files,removed=>{
  fileDrafts.set(draftOwner(),draftFiles().filter(file=>file!==removed));URL.revokeObjectURL(removed.url);refreshState()
 }))}
}
function pickFiles(){
 const owner=draftOwner(),input=document.createElement('input');input.type='file';input.multiple=true;
 input.onchange=()=>{fileDrafts.set(owner,[...(fileDrafts.get(owner)||[]),...Array.from(input.files,file=>({name:file.name,type:file.type,url:URL.createObjectURL(file)}))]);refreshState()};input.click()
}
function renderNotebookList(spec){
 const template=byId(spec.template);template.hidden=true;template.style.display='none';
 for(const old of template.parentElement.querySelectorAll('[data-conversation-row]'))old.remove();
 const nodes=[],query=String(state.query||'').trim().toLowerCase();
 for(const conversation of conversations){
  if(!spec.search&&!state.treeOpen)continue;
  const hits=spec.search?conversation.turns.map((body,i)=>[body,i]).filter(([body])=>[body,conversation.title].some(x=>x.toLowerCase().includes(query))):[[conversation.title,conversation.turns.length-1]];
  for(const [body,index] of hits){
   const item=template.cloneNode(true);item.hidden=false;item.style.display='flex';item.querySelector('#'+CSS.escape(spec.text)).textContent=body;clearIds(item);
   item.dataset.conversationRow='';const open=()=>{openConversation(conversation,index);navigate('NFlow')};
   item.onclick=open;item.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();open()}};
   if(!spec.search)onHold(item,()=>{openConversation(conversation,index);navigate('NMenu')});
   nodes.push(item);
  }
 }
 template.after(...nodes);
}
function renderNotebookTurns(spec){
 const container=byId(spec.container),bubble=byId(spec.bubble),toolbar=byId(spec.actions),status=byId(spec.status);
 container.style.overflowY='auto';container.style.minHeight='0';
 for(const old of container.querySelectorAll('[data-extra-turn]'))old.remove();
 if(!activeConversation)return;
 bubble.querySelector('.note-files')?.remove();
 const before=[],after=[];
 activeConversation.turns.forEach((body,index)=>{
  if(index===activeTurn)return;
  const note=bubble.cloneNode(true),actions=toolbar.cloneNode(true),feedback=status.cloneNode(true);
  const edit=()=>{openConversation(activeConversation,index);navigate('NNote')};
  note.querySelector('#'+CSS.escape(spec.source)).textContent=body;onHold(note,edit);
  const files=activeConversation.files?.[index];if(files?.length)note.append(fileStrip(files));
  const memory=spec.memory&&feedback.querySelector('#'+CSS.escape(spec.memory));
  feedback.querySelector('[data-memory-source]')?.remove();
  if(memory){
   memory.setAttribute('aria-expanded','false');memory.setAttribute('aria-label','展开记忆依据');
   memory.onclick=()=>toggleNoteMemory(memory,body);
   memory.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();toggleNoteMemory(memory,body)}};
  }
  if(spec.menu){
   const menu=feedback.querySelector('#'+CSS.escape(spec.menu));
   const manage=()=>{openConversation(activeConversation,index);choose(screens.get(current).actions.find(a=>a.nodeId===spec.menu))};
   menu.onclick=manage;menu.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();manage()}};
  }
  for(const [id,fn] of [[spec.edit,edit],[spec.copy,()=>copyNote(body)]]){
   const b=actions.querySelector('#'+CSS.escape(id));b.onclick=fn;b.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();fn()}};
  }
  for(const el of [note,actions,feedback]){clearIds(el);el.dataset.extraTurn='';(index<activeTurn?before:after).push(el)}
 });
 const files=activeConversation.files?.[activeTurn];if(files?.length)bubble.append(fileStrip(files));
 bubble.before(...before);status.after(...after);
}
function fit(){const s=screens.get(current),height=s.viewportHeight||s.height,scale=Math.min(1,stage.clientWidth/s.width);device.style.width=s.width+'px';device.style.height=height+'px';device.style.transform='scale('+scale+')';stage.style.height=height*scale+'px'}
function announce(message){document.getElementById('announcer').textContent=message}
function openDialog(text,label){
 const active=document.activeElement;if(!dialog.contains(active))dialogFocus=active;document.getElementById('dialog-title').textContent=label||'演示说明';document.getElementById('dialog-message').textContent=text||'';document.getElementById('dialog-options').replaceChildren();document.getElementById('dialog-input').hidden=true;document.getElementById('prompt-label').hidden=true;document.getElementById('dialog-close').textContent='知道了';if(!dialog.open)dialog.showModal();
}
function message(text,label){openDialog(text,label);document.getElementById('dialog-close').focus()}
function brandIcon(brand){
 const icon=document.createElement('span');icon.className='provider-icon';icon.ariaHidden='true';
 const path=glyphs[brand]||glyphs.connection;
 icon.style.setProperty('--glyph','url('+path+')');return icon;
}
function choose(a){
 openDialog(a.message,a.dialogTitle||a.label);document.getElementById('dialog-close').textContent='取消';
 for(const option of a.choices){
  const button=document.createElement('button');button.type='button';
  if(option.brand)button.append(brandIcon(option.brand),' ');
  button.append(option.label);button.onclick=()=>{dialog.close();act(option)};document.getElementById('dialog-options').append(button)
 }
 document.getElementById('dialog-options').firstElementChild?.focus();
}
function promptAction(a){
 const spec=a.prompt;openDialog('',spec.title||a.label);const input=document.getElementById('dialog-input');document.getElementById('prompt-label').textContent=spec.label||'名称';input.hidden=false;document.getElementById('prompt-label').hidden=false;const before=String(state[spec.stateKey]??spec.initialValue??'');input.value=before;const confirm=document.createElement('button');confirm.type='button';confirm.textContent=spec.confirmLabel||'保存';const submit=()=>{const value=input.value.trim();if(!value){document.getElementById('dialog-message').textContent='请填写'+(spec.label||'名称')+'。';input.focus();return}if(value===before.trim()){dialog.close();announce('内容未改变');return}dialog.close();act({...a,prompt:null,setState:{...a.setState,[spec.stateKey]:value}})};confirm.onclick=submit;input.onkeydown=event=>{if(event.key==='Enter'){event.preventDefault();submit()}};document.getElementById('dialog-options').append(confirm);document.getElementById('dialog-close').textContent='取消';input.focus();input.select();
}
function format(text){return String(text).replace(/\{([\w]+)\}/g,(_,key)=>String(state[key]??''))}
function refreshState(){
 const s=screens.get(current);
 if(s.modeSwitch){
  const group=byId(s.modeSwitch);
  group.setAttribute('role','radiogroup');group.setAttribute('aria-label','颜色模式');
  for(const a of s.actions.filter(a=>a.role==='radio'&&a.setState?.colorMode)){
   const el=byId(a.nodeId),selected=state.colorMode===a.setState.colorMode;
   el.setAttribute('aria-checked',String(selected));el.tabIndex=selected?0:-1;
  }
 }
 if(s.notebookCounts){
  const total=conversations.reduce((count,c)=>count+c.turns.length,0);
  Object.entries(s.notebookCounts).forEach(([id,key])=>{byId(id).textContent=String(key==='conversations'?conversations.length:total)});
 }
 if(state.colorMode)document.documentElement.dataset.theme=({'深色':'dark','浅色':'light'})[state.colorMode]||'system';
 if(s.documentSections){
  for(const action of s.actions.filter(item=>Number.isInteger(item.section))){
   const row=byId(action.nodeId),open=state.documentSection===action.section;
   const details=row.nextElementSibling?.hasAttribute('data-section')?row.nextElementSibling:null;
   row.setAttribute('aria-expanded',String(open));
   if(!open){details?.remove();continue}
   if(!details){const para=document.createElement('p');para.dataset.section='';para.style.cssText='margin:0;padding:8px 16px 16px';para.textContent=s.documentSections[action.section][1];row.after(para)}
  }
 }
 if(s.recommendations){
  const spec=s.recommendations;
  spec.cards.forEach(([id,label],index)=>{
   const item=spec.items[((state.cardOffset||0)+index)%spec.items.length];
   byId(label).textContent=item[0];byId(id).setAttribute('aria-label',item[0]);
  });
 }
 if(s.providerImage){
  const slot=byId(s.providerImage);
  const brand=({'DeepSeek':'deepseek','千问':'qwen','智谱':'zhipu','MiniMax':'minimax'})[state.provider];
  if(slot.dataset.brand!==(brand||'')){slot.style.backgroundImage='none';slot.replaceChildren(brandIcon(brand));slot.dataset.brand=brand||''}
  const endpoint=s.fields.find(field=>field.stateKey==='address'),field=endpoint&&byId(endpoint.nodeId);
  if(field){field.contentEditable=state.provider==='自定义供应商'?'plaintext-only':'false';field.setAttribute('aria-readonly',String(state.provider!=='自定义供应商'))}
 }
 for(const b of s.bindings||[]){const el=byId(b.nodeId),base=bindingBases.get(b),key=String(state[b.key]);
  if(b.textByValue){el.textContent=Object.hasOwn(b.textByValue,key)?format(b.textByValue[key]):base.text}
  else if(b.textFromState){el.textContent=(b.prefix||'')+String(state[b.textFromState]??'')+(b.suffix||'')}
  else if(b.key&&!b.visibleByValue&&!b.styleByValue){el.textContent=state[b.key]===undefined?base.text:String(state[b.key])}
  if(b.visibleByValue)el.hidden=Object.hasOwn(b.visibleByValue,key)?!b.visibleByValue[key]:base.hidden;
  if(b.showRecord){const q=String(state[b.searchKey]||'').trim().toLowerCase();el.hidden=!state.hasNote||!!(b.group&&!state[b.group])||!!(q&&![state.title,state.note].some(t=>String(t||'').toLowerCase().includes(q)))}
  if(b.styleByValue){const values=b.styleByValue[key]||{};for(const property of Object.keys(base.styles)){const value=values[property]??base.styles[property];property.startsWith('--')?el.style.setProperty(property,value):el.style[property]=value}}
 }
 for(const a of s.actions){const el=byId(a.nodeId);if(a.choice){const chosen=state[a.choice.key]===a.choice.value,visual=choiceBases.get(a.choice.key)?.[chosen?'on':'off'];el.setAttribute('aria-pressed',String(chosen));if(visual){Object.assign(el.style,visual.styles);for(const child of el.children)child.style.color=visual.color}}if(a.toggle)el.setAttribute('aria-checked',String(!!state[a.toggle.key]));else if(a.toggleState)el.setAttribute('aria-expanded',String(!!state[a.toggleState]));if(a.requiresText){const enabled=String(state[a.requiresText]??'').trim().length>0;el.setAttribute('aria-disabled',String(!enabled));el.tabIndex=enabled?0:-1;if(el.tagName==='BUTTON')el.disabled=!enabled;const base=actionBases.get(a),values=enabled?(a.enabledStyles||base):(a.disabledStyles||{opacity:'0.48',boxShadow:'none'});for(const key of Object.keys(base))el.style[key]=values[key]??base[key]}}
 for(const a of s.actions.filter(item=>item.composer)) {
  const el=byId(a.nodeId),ready=!!String(state[a.composer.key]||'').trim()||draftFiles().length>0,name=ready?'发送':'语音输入';
  if(el.getAttribute('aria-label')!==name||!el.querySelector('.composer-glyph')){
   el.setAttribute('aria-label',name);
   const icon=document.createElement('span');icon.className='composer-glyph';icon.style.setProperty('--glyph','url('+(ready?glyphs.send:glyphs.voice)+')');el.replaceChildren(icon);
  }
 }
 const large=state.textSize==='large'||state.textScale==='大号'||state.textScale==='特大';for(const item of fontBases){item.el.style.fontSize=large?'18px':item.fontSize;item.el.style.lineHeight=large?'28px':item.lineHeight}
 if(rootBase){const source=root.firstElementChild;source.style.height=large?'auto':rootBase.height;source.style.minHeight=large?Math.max(s.height,s.viewportHeight||0)+'px':rootBase.minHeight;source.style.overflow=large?'visible':rootBase.overflow}
 for(const field of s.fields||[]){if(field.stateKey==='draft'){refreshComposer(s,field);continue}const el=byId(field.nodeId),value=String(state[field.stateKey]??'');if(el.textContent!==value)el.textContent=value;const lineHeight=parseFloat(getComputedStyle(el).lineHeight)||26;el.style.maxHeight=(field.maxHeight||lineHeight*(field.maxLines||4))+'px'}
 if(s.notebookList)renderNotebookList(s.notebookList);
 if(s.notebookTurn)renderNotebookTurns(s.notebookTurn);
}
function resolve(mapping,fallback){return mapping?mapping.cases[String(state[mapping.key])]??fallback:fallback}
function navigate(id,options={}){
 if(!screens.has(id))return;const previous=current;if(!options.clearScroll)scrollPositions[previous]=root.scrollTop;
 if(options.remember)returns[options.remember]={id:previous,focus:options.focus,position};
 if(options.push!==false)trail.push({id:previous,focus:options.focus,position});
 if(!options.replace)position++;current=id;render(options.restoreFocus);
 history[options.replace?'replaceState':'pushState']({screen:current,trail:[...trail],position},'', '#'+current);
}
function visitHistory(destination,note){
 scrollPositions[current]=root.scrollTop;
 if(Number.isInteger(destination.position)&&destination.position<position){pendingFocus=destination.focus;pendingMessage=note||null;history.go(destination.position-position);return true}
 navigate(destination.id,{push:false,restoreFocus:destination.focus});return false;
}
function back(){if(!trail.length){if(current!==data.start)navigate(data.start,{push:false});return}visitHistory(trail[trail.length-1])}
function finishSetup(){
 const origin=[...trail].reverse().find(item=>item.id!=='NSetup'&&item.id!=='NSetupModel');
 if(origin)visitHistory(origin);else {trail=[];navigate('NHome',{push:false,replace:true})}
}
function downloadMarkdown(filename,contents){
 const url=URL.createObjectURL(new Blob([contents],{type:'text/markdown;charset=utf-8'}));
 const link=document.createElement('a');link.href=url;link.download=filename;link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
}
function act(a){
 if(a.attachFiles){pickFiles();return}
 if(a.finishSetup){finishSetup();return}
 if(a.saveDemoModel){
  if(!state.demoKey||!String(state.model||'').trim()){message('点密钥栏使用演示密钥，再填写回应模型。','配置模型');return}
  state.hasDemoConnection=true;refreshState();
  if(a.saveDemoModel==='finish')finishSetup();
  else message('演示接入设置已保存。','API 接入');
  return;
 }
 if(a.removeDemoModel){
  for(const key of ['provider','protocol','address','model','titleModel','demoKey','hasDemoConnection'])state[key]=data.defaultState[key];
  refreshState();announce('已移除接入');return;
 }
 if(Number.isInteger(a.section)){state.documentSection=state.documentSection===a.section?null:a.section;refreshState();return}
 if(a.recommendation!==undefined){
  const spec=screens.get(current).recommendations;
  const prompt=spec.items[((state.cardOffset||0)+a.recommendation)%spec.items.length][1];
  const prior=String(state.draft||'');
  state.draft=prior.trim()&&!prior.endsWith(prompt)?prior.replace(/\s+$/,'')+'\n'+prompt:(!prior.trim()?prompt:prior);
  refreshState();const editor=root.querySelector('.note-editor');editor.focus();editor.setSelectionRange(editor.value.length,editor.value.length);editor.scrollTop=editor.scrollHeight;
  return;
 }
 if(a.rotateQuestions){const size=screens.get(current).recommendations.items.length;state.cardOffset=((state.cardOffset||0)+2)%size;refreshState();return}
 if(a.setProtocol){const config=screens.get(current).providers[state.provider];if(state.protocol!==a.setProtocol)state.demoKey='';state.protocol=a.setProtocol;if(config&&state.provider!=='自定义供应商')state.address=config[a.setProtocol];refreshState();return}
 if(a.setProvider){
  const config=screens.get(current).providers[a.setProvider];if(state.provider===a.setProvider)return;
  state.provider=a.setProvider;state.protocol=config.protocol;state.address=config[config.protocol];state.model=config.model;state.titleModel='';state.demoKey='';refreshState();return;
 }
 if(a.showMemory){toggleNoteMemory(byId(a.nodeId),state.note);return}
 if(a.copyFromState){
  copyNote(String(state[a.copyFromState]||''));return;
 }
 if(a.openProject){
  window.open('https://github.com/155TuT/PebblePile','_blank','noopener,noreferrer');return;
 }
 if(a.composer){
  const c=a.composer, value=String(state[c.key]||'').trim();
  const files=draftFiles(),owner=draftOwner();
  if(!value&&!files.length){message('系统听写会先把文字放进输入框，供你核对。','语音输入');return}
  if(!screens.get(c.send)?.notebookTurn){state[c.bodyKey]=value;state[c.titleKey]=value;state[c.visibleKey]=true;state[c.key]='';navigate(c.send);return}
  if(!activeConversation||current==='NHome'||current==='NDraft'){
   activeConversation={title:(value.split('\n')[0]||files[0].name).slice(0,32),turns:[]};
  }
  (activeConversation.files||=[])[activeConversation.turns.length]=files;
  fileDrafts.delete(owner);activeConversation.turns.push(value);
  conversations=[activeConversation,...conversations.filter(item=>item!==activeConversation)];
  openConversation(activeConversation);state[c.visibleKey]=true;state[c.key]='';navigate(c.send);return;
 }
 if(a.downloadPreview){
  const sections=screens.get(current).documentSections;
  const contents='# 个人记忆与偏好\n\n'+(sections?sections.map(([title,body])=>'## '+title+'\n\n'+body).join('\n\n'):byId(a.downloadPreview).innerText.split('\n').filter(Boolean).join('\n\n'))+'\n';
  downloadMarkdown('叠石-虚构资料示例.md',contents);return;
 }
 if(a.exportNotes){
  const all=a.exportNotes==='all',contents=all?conversations.map(c=>'## '+c.title+'\n\n'+c.turns.join('\n\n')).join('\n\n'):state.note;
  downloadMarkdown(all?'叠石-全部笔记.md':'叠石-笔记.md',(all?'# 全部笔记\n\n':'')+contents+'\n');return;
 }
 if(a.requiresText&&!String(state[a.requiresText]??'').trim())return;
 if(a.choices){choose(a);return}if(a.prompt){promptAction(a);return}
 if(a.newConversation){activeConversation=null;state.draft=''}
 if(a.saveTurn&&activeConversation)activeConversation.turns[activeTurn]=state.editNote;
 if(a.renameConversation&&activeConversation)activeConversation.title=a.setState.title;
 if(a.deleteConversation){for(const file of [...(activeConversation?.files||[]).flat(),...(fileDrafts.get(activeConversation)||[])]){if(file)URL.revokeObjectURL(file.url)}fileDrafts.delete(activeConversation);conversations=conversations.filter(item=>item!==activeConversation);activeConversation=null}
 if(a.setState)Object.assign(state,a.setState);for(const [target,source] of Object.entries(a.setStateFrom||{}))state[target]=state[source];const toggleKey=a.toggle?.key||a.toggleState;if(toggleKey)state[toggleKey]=!state[toggleKey];if(a.choice)state[a.choice.key]=a.choice.value;refreshState();
 const target=resolve(a.targetByState,a.target),note=resolve(a.messageByState,a.message);let deferred=false;
 if(target==='back')back();
 else if(target?.startsWith('return:')){const key=target.slice(7),destination=returns[key]||{id:data.returnTargets[key]||data.start};deferred=visitHistory(destination,note?{text:note,label:a.messageTitle}:null)}
 else if(target)navigate(target,{remember:a.rememberReturn,focus:a.nodeId});
 if(note&&!deferred)message(note,a.messageTitle||'演示说明');else if(a.choice)announce(a.label+'，已选择');
}
function render(focusId){
 if((current==='NFlow'||current==='NNote'||current==='NMenu')&&!activeConversation&&conversations.length)openConversation(conversations[0]);
 if(current==='NNote'&&activeConversation)state.editNote=activeConversation.turns[activeTurn];
 const s=screens.get(current);Object.assign(state,s.onEnterState||{});root.innerHTML=s.html;title.textContent=s.id+' · '+s.title;picker.value=s.id;description.textContent=s.description||'';
 clearInterval(render.rotation);
 render.welcomeObserver?.disconnect();
 if(s.recommendations){
  const heading=byId(s.recommendations.rotate).parentElement,space=heading.parentElement;
  heading.classList.add('welcome-heading');heading.previousElementSibling.classList.add('welcome-date');
  space.classList.add('welcome-space');
  render.welcomeObserver=new ResizeObserver(()=>space.classList.toggle('compact',space.clientHeight<224));
  render.welcomeObserver.observe(space);
 }
 if(s.recommendations&&!matchMedia('(prefers-reduced-motion: reduce)').matches)render.rotation=setInterval(()=>{
  if(!document.hidden&&!dialog.open&&!String(state.draft||'').trim()&&!draftFiles().length&&!root.contains(document.activeElement))act({rotateQuestions:true})
 },12000);
 for(const path of root.querySelectorAll('svg [stroke]:not([stroke="none"])'))path.style.setProperty('--pp-path-ink',path.getAttribute('stroke'));
 const source=root.firstElementChild;rootBase=source?{height:source.style.height,minHeight:source.style.minHeight,overflow:source.style.overflow}:null;fontBases=[];for(const el of root.querySelectorAll('[id]')){const c=getComputedStyle(el);if(parseFloat(c.fontSize)===16&&parseFloat(c.lineHeight)===26&&parseFloat(c.fontWeight)<=400&&Array.from(el.childNodes).some(n=>n.nodeType===Node.TEXT_NODE&&n.textContent.trim()))fontBases.push({el,fontSize:el.style.fontSize,lineHeight:el.style.lineHeight})}
 for(const button of document.querySelectorAll('[data-screen-id]'))button.setAttribute('aria-current',button.dataset.screenId===current?'page':'false');backButton.disabled=!trail.length&&current===data.start;
 choiceBases=new Map();for(const a of s.actions.filter(a=>a.choice)){const key=a.choice.key,initial=s.onEnterState?.[key]??data.defaultState[key],el=byId(a.nodeId),group=choiceBases.get(key)||{};group[a.choice.value===initial?'on':'off']={styles:Object.fromEntries(['backgroundColor','borderColor','borderWidth','borderStyle','boxShadow'].map(p=>[p,el.style[p]])),color:el.firstElementChild?.style.color||''};choiceBases.set(key,group)}
 actionBases=new Map();for(const a of s.actions){const el=byId(a.nodeId);el.dataset.prototypeAction='';el.setAttribute('aria-label',a.label);if(a.requiresText){const keys=[...new Set(['opacity','boxShadow',...Object.keys(a.enabledStyles||{}),...Object.keys(a.disabledStyles||{})])];actionBases.set(a,Object.fromEntries(keys.map(key=>[key,el.style[key]])))}if(!['BUTTON','A','INPUT','SELECT','TEXTAREA'].includes(el.tagName)){el.setAttribute('role',a.role||(a.toggle?'switch':'button'));el.tabIndex=0;el.addEventListener('keydown',event=>{if(event.key==='Enter'||event.key===' '){event.preventDefault();event.stopPropagation();act(a)}})}el.addEventListener('click',event=>{event.preventDefault();event.stopPropagation();act(a)})}
 for(const a of s.actions.filter(item=>item.longPressTarget)){
  const el=byId(a.nodeId);let timer;
  const stop=()=>clearTimeout(timer),open=()=>{stop();navigate(a.longPressTarget,{focus:a.nodeId})};
  el.addEventListener('pointerdown',e=>{if(e.button===0)timer=setTimeout(open,500)});
  for(const event of ['pointerup','pointercancel','pointerleave'])el.addEventListener(event,stop);
  el.addEventListener('contextmenu',e=>{e.preventDefault();open()});
  el.addEventListener('keydown',e=>{if(e.key==='ContextMenu'||(e.shiftKey&&e.key==='F10')){e.preventDefault();open()}});
 }
 if(s.modeSwitch)byId(s.modeSwitch).addEventListener('keydown',event=>{
  const keys=['ArrowLeft','ArrowRight','Home','End'];if(!keys.includes(event.key))return;
  const options=s.actions.filter(a=>a.role==='radio'&&a.setState?.colorMode);
  const i=options.findIndex(a=>a.setState.colorMode===state.colorMode),last=options.length-1;
  const next=event.key==='Home'?0:event.key==='End'?last:(i+(event.key==='ArrowRight'?1:last))%options.length;
  event.preventDefault();act(options[next]);byId(options[next].nodeId).focus();
 });
 for(const spec of s.sliders||[]){
  const hit=byId(spec.touchNodeId),track=byId(spec.nodeId),thumb=byId(spec.thumbNodeId),input=document.createElement('input');
  hit.classList.add('prototype-slider-hit');track.classList.add('prototype-slider-track');thumb.style.position='relative';
  input.type='range';input.min=0;input.max=spec.values.length-1;input.step=1;input.value=Math.max(0,spec.values.indexOf(state[spec.stateKey]));
  input.setAttribute('aria-label',spec.label);
  const edgeInset=parseFloat(thumb.style.marginLeft)||0,thumbSlot=parseFloat(thumb.style.width)+edgeInset*2;
  const positionThumb=()=>{
   const fraction=input.valueAsNumber/Number(input.max),percent=(100*fraction)+'%';
   thumb.style.marginLeft='calc('+edgeInset+'px + '+percent+' - '+thumbSlot*fraction+'px)';
   track.style.setProperty('--slider-fill',percent);input.setAttribute('aria-valuetext',spec.values[input.value]);
  };
  hit.append(input);positionThumb();
  input.oninput=positionThumb;
  input.onchange=()=>{state[spec.stateKey]=spec.values[input.value];refreshState()};
 }
 bindingBases=new Map();for(const b of s.bindings||[]){const el=byId(b.nodeId),properties=[...new Set(Object.values(b.styleByValue||{}).flatMap(x=>Object.keys(x)))];bindingBases.set(b,{text:el.textContent,hidden:el.hidden,styles:Object.fromEntries(properties.map(p=>[p,p.startsWith('--')?el.style.getPropertyValue(p):el.style[p]]))})}
 for(const field of s.fields||[]){if(field.stateKey==='draft'){mountComposer(s,field);continue}const el=byId(field.nodeId);el.contentEditable='plaintext-only';el.classList.add('prototype-field');el.dataset.placeholder=field.placeholder||'';el.setAttribute('role','textbox');el.setAttribute('aria-label',field.label);el.setAttribute('aria-multiline',String(!field.singleLine));if(field.placeholder)el.dataset.placeholder=field.placeholder;if(field.singleLine){el.style.whiteSpace='nowrap';el.addEventListener('beforeinput',e=>{if(['insertParagraph','insertLineBreak'].includes(e.inputType))e.preventDefault()})};el.tabIndex=0;const lineHeight=parseFloat(getComputedStyle(el).lineHeight)||26;el.style.maxHeight=(field.maxHeight||lineHeight*(field.maxLines||4))+'px';el.style.overflowY='auto';if(state[field.stateKey]===undefined)state[field.stateKey]=field.initialValue??el.textContent;el.textContent=state[field.stateKey];el.addEventListener('input',()=>{state[field.stateKey]=el.textContent;refreshState()})}
 const transitions=document.getElementById('guide-transitions');transitions.replaceChildren();if(s.demoTransitions?.length){const label=document.createElement('p');label.textContent='模拟状态变化';transitions.append(label);for(const a of s.demoTransitions){const button=document.createElement('button');button.type='button';button.textContent=a.label;button.dataset.demoTransition='';button.onclick=()=>act(a);transitions.append(button)}}
 refreshState();fit();root.scrollTop=scrollPositions[current]||0;announce(s.title);if(!dialog.open)(focusId&&byId(focusId)||title).focus({preventScroll:true});
}
for(const s of data.screens){picker.add(new Option(s.id+' · '+s.title,s.id));const li=document.createElement('li'),button=document.createElement('button');button.type='button';button.dataset.screenId=s.id;button.textContent=s.id+' · '+s.title;button.onclick=()=>navigate(s.id);li.append(button);document.getElementById('screen-list').append(li)}
dialog.addEventListener('keydown',event=>{if(event.key!=='Tab')return;const stops=Array.from(dialog.querySelectorAll('button,input,[tabindex="0"]')).filter(el=>!el.hidden&&!el.disabled&&el.getClientRects().length),first=stops[0],last=stops[stops.length-1];if(!first)return;if(event.shiftKey&&document.activeElement===first){event.preventDefault();last.focus()}else if(!event.shiftKey&&document.activeElement===last){event.preventDefault();first.focus()}});
picker.onchange=()=>navigate(picker.value);backButton.onclick=back;document.getElementById('guide-reset').onclick=()=>{for(const files of [...fileDrafts.values(),...conversations.flatMap(c=>c.files||[])])for(const f of files||[])URL.revokeObjectURL(f.url);fileDrafts.clear();render.seededDraft=false;state={...data.defaultState};conversations=state.hasNote?[sampleConversation()]:[];activeConversation=null;activeTurn=0;returns={};trail=[];scrollPositions={};navigate(data.start,{push:false,replace:true,clearScroll:true})};document.getElementById('guide-hotspots').onclick=event=>{const enabled=document.body.classList.toggle('show-hotspots');event.currentTarget.setAttribute('aria-pressed',String(enabled))};document.getElementById('dialog-close').onclick=()=>dialog.close();dialog.addEventListener('close',()=>{if(!dialog.open&&dialogFocus?.isConnected)dialogFocus.focus()});dialog.addEventListener('click',event=>{if(event.target===dialog){const r=dialog.getBoundingClientRect();if(event.clientX<r.left||event.clientX>r.right||event.clientY<r.top||event.clientY>r.bottom)dialog.close()}});document.addEventListener('keydown',event=>{if(event.key==='Escape'&&!dialog.open){event.preventDefault();back()}});window.addEventListener('popstate',event=>{const id=event.state?.screen||location.hash.slice(1);if(screens.has(id)){scrollPositions[current]=root.scrollTop;current=id;trail=event.state?.trail||[];position=event.state?.position||0;render(pendingFocus);pendingFocus=null;if(pendingMessage){message(pendingMessage.text,pendingMessage.label);pendingMessage=null}}});new ResizeObserver(fit).observe(stage);const linked=location.hash.slice(1);if(screens.has(linked))current=linked;history.replaceState({screen:current,trail:[],position},'','#'+current);render();
})();
</script></body></html>
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", action="append", type=Path, help="Input manifest; may be repeated")
    parser.add_argument("--output", type=Path, default=REPO / "assets/prototype")
    parser.add_argument("--start", help="Initial screen id; defaults to H1 or the first screen")
    parser.add_argument("--check", action="store_true", help="Validate inputs without writing files")
    args = parser.parse_args()
    manifests = args.manifest or [REPO / "assets/prototype/source/manifest.json"]
    try:
        result = build(manifests, args.output, args.start, args.check)
    except (SourceError, OSError, ValueError) as exc:
        parser.error(str(exc))
    print(f"{'Validated' if args.check else 'Built'} {len(result['screens'])} screens, {sum(len(s['actions']) for s in result['screens'])} actions")


if __name__ == "__main__":
    main()
