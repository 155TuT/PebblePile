"""Deterministic, inspectable research implementation. Inputs contain no answer keys."""
from collections import Counter, defaultdict
from dataclasses import dataclass, field
import json
from math import log
from pathlib import Path
import re


RULES = json.loads(Path(__file__).with_name("rules.json").read_text(encoding="utf-8"))
TOPICS = RULES["topics"]
ATTRIBUTES = RULES["attributes"]
SCOPES = RULES["scopes"]


@dataclass
class Note:
    id: str
    version: int
    session: str
    first_at: int
    role: str
    text: str
    event: str
    reviews: dict = field(default_factory=dict)

    @property
    def ref(self):
        return f"{self.id}@{self.version}"

    @property
    def identity(self):
        if self.event:
            return "id:" + self.event
        return "text:" + self.text.strip().replace("\r\n", "\n").replace("\r", "\n")


def visible(ops, cutoff):
    """Replay an individual notebook up to the time of the query."""
    notes = {}
    versions = {}
    for at, op in enumerate(ops, 1):
        if at > cutoff:
            break
        kind, key = op[:2]
        old = notes.get(key)
        if kind == "write":
            _, _, session, role, event, body = op
            assert role in {"本人", "转存", "助手"} and body.strip()
            assert key not in versions or old, "deleted IDs cannot be reused"
            if old:
                assert (session, role, event) == (old.session, old.role, old.event)
            version = versions.get(key, 0) + 1
            notes[key] = Note(key, version, session, old.first_at if old else at, role, body, event)
            versions[key] = version
        elif kind == "delete":
            del notes[key]
        elif kind == "review":
            _, _, version, topic, action = op
            assert old and old.version == version and topic in TOPICS
            assert action in {"确认", "排除"}
            assert topic in {tag.name for tag in tags(old.text)}
            old.reviews[topic] = action
        else:
            raise ValueError(kind)
    return list(notes.values())


@dataclass(frozen=True)
class Tag:
    name: str
    start: int
    end: int
    review: str


def tags(text, reviews=None):
    hits = []
    for name, words in TOPICS.items():
        offsets = [(text.index(w), -len(w)) for w in set(words + [name]) if w in text]
        if offsets:
            start, neg_size = min(offsets)
            hits.append(Tag(name, start, start - neg_size, (reviews or {}).get(name, "待核对")))
    return hits


@dataclass(frozen=True)
class Evidence:
    key: str
    scope: str
    sign: int
    kind: str
    ref: str
    start: int
    end: int
    event: str
    order: tuple


def joined(words):
    return "|".join(re.escape(w) for w in sorted(words, key=len, reverse=True))


ALIASES = {alias: key for key, spec in ATTRIBUTES.items() for alias in spec["aliases"]}
PREFIX = rf"(?P<scope>{joined(SCOPES)})?[，, ]*我"
TARGET = rf"(?P<target>{joined(ALIASES)})(?:的)?(?:环境|自习|路线|方案|讲义|会议|晚餐|运动)?"
DECLARATION = re.compile(PREFIX + r"(?P<verb>更喜欢|偏好|喜欢|不再喜欢|不喜欢|讨厌)" + TARGET)
EXPERIENCE = re.compile(PREFIX + r"(?:这次|昨天|今天)?(?:选了|试了|用了)" + TARGET +
                        r"[，,](?:我)?(?:觉得|感觉)(?P<verdict>满意|合适|不满意|不合适)")


def extract(note):
    if note.role != "本人" or re.search(r"[「」“”\"『』]|(?:^|[。！？\n])\s*(?:转述|摘录|转发|室友说|同事说)", note.text):
        return []
    found = []
    for sentence in re.finditer(r"[^。！？!?；;\n]+[。！？!?；;]*", note.text):
        raw = sentence.group().strip()
        if "？" in raw or "?" in raw:
            continue
        body = raw.rstrip("。！!；;").strip()
        match = DECLARATION.fullmatch(body)
        if match:
            sign = {"不再喜欢": 0, "不喜欢": -1, "讨厌": -1}.get(match["verb"], 1)
            kind = "自述"
        else:
            match = EXPERIENCE.fullmatch(body)
            if not match:
                continue
            sign = -1 if match["verdict"].startswith("不") else 1
            kind = "经历"
        key = ALIASES[match["target"]]
        if note.reviews.get(ATTRIBUTES[key]["topic"]) == "排除":
            continue
        start = sentence.start() + sentence.group().index(body)
        found.append(Evidence(key, match["scope"] or "一般", sign, kind, note.ref,
                              start, start + len(body), note.identity, (note.session, note.first_at, start)))
    return found


@dataclass(frozen=True)
class Preference:
    key: str
    scope: str
    sign: int
    status: str
    evidence: tuple


def profile(notes):
    grouped = defaultdict(list)
    excluded = {(n.identity, topic) for n in notes for topic, state in n.reviews.items() if state == "排除"}
    for note in notes:
        for e in extract(note):
            if (e.event, ATTRIBUTES[e.key]["topic"]) not in excluded:
                grouped[e.key, e.scope].append(e)
    result = []
    for (key, scope), observations in sorted(grouped.items()):
        stated = [e for e in observations if e.kind == "自述"]
        if stated:
            latest = max(stated, key=lambda e: e.order)
            result.append(Preference(key, scope, latest.sign, "自述" if latest.sign else "撤回", (latest,)))
            continue
        events = defaultdict(list)
        for observation in observations:
            events[observation.event].append(observation)
        votes = []
        for copies in events.values():
            signs = {e.sign for e in copies}
            if len(signs) == 1:
                votes.append(max(copies, key=lambda e: e.order))
        total = len(votes)
        balance = sum(e.sign for e in votes)
        majority = (total + abs(balance)) // 2
        status = "弱候选"
        if len(votes) < len(events) or (total and majority / total < RULES["min_agreement"]):
            status = "有冲突"
        elif majority >= RULES["min_independent"]:
            status = "推断"
        sign = 0 if status == "有冲突" else (balance > 0) - (balance < 0)
        result.append(Preference(key, scope, sign, status, tuple(observations)))
    return result


def words(text):
    return {w[i:i+2] for w in re.findall(r"[\w]+", text.lower()) for i in range(len(w)-1)}


def raw_line(note):
    review = " ".join(k + v for k, v in sorted(note.reviews.items()))
    fields = [note.ref, note.session, note.role, note.event, review, note.text]
    return " ".join(filter(None, fields))


def context(notes, question, arm, budget):
    if arm == "full":
        return "\n".join(map(raw_line, notes)), {n.ref for n in notes}
    if arm == "recent":
        selected, used = [], 0
        for n in reversed(notes):
            cost = len(raw_line(n)) + bool(selected)
            if used + cost > budget:
                break
            selected.append(n)
            used += cost
        return "\n".join(raw_line(n) for n in reversed(selected)), {n.ref for n in selected}
    pieces, refs = [], set()
    query_words = words(question)
    query_topics = {tag.name for tag in tags(question)}
    query_keys = {key for alias, key in ALIASES.items() if alias in question}
    query_topics.update(ATTRIBUTES[k]["topic"] for k in query_keys)
    scopes = {scope for scope in SCOPES if scope in question}
    by_ref = {n.ref: n for n in notes}

    def append(lines):
        if len("\n".join(pieces + lines)) > budget:
            return False
        pieces.extend(lines)
        return True

    if arm == "memory":
        states = profile(notes)
        specific = {p.key for p in states if p.scope in scopes and p.status != "弱候选"}
        candidates = [p for p in states if p.status in {"自述", "推断", "撤回"}
                      and not (p.scope == "一般" and p.key in specific)
                      and (p.scope == "一般" or p.scope in scopes)
                      and (p.key in query_keys or ATTRIBUTES[p.key]["topic"] in query_topics)]
        for p in sorted(candidates, key=lambda p: (p.key not in query_keys, p.scope == "一般", p.key)):
            independent = {e.event: e.ref for e in sorted(p.evidence, key=lambda e: e.order)}
            sources = list(dict.fromkeys(independent.values()))
            label = {1: "喜欢", -1: "不喜欢", 0: "收回原先对该项的偏好，涉及"}[p.sign]
            card = f"{p.status} {p.scope} {label}{p.key} ({', '.join(sources)})"
            missing = [r for r in sources if r not in refs]
            if append([card] + [raw_line(by_ref[r]) for r in missing]):
                refs.update(missing)
    ranked = []
    terms = {n.ref: words(n.text) for n in notes}
    frequencies = Counter(w for term_set in terms.values() for w in term_set)
    for n in notes:
        overlap = sum(1 + log((len(notes)+1)/(frequencies[w]+1))
                      for w in sorted(query_words & terms[n.ref]))
        topic_score = 0
        if arm in {"tags", "memory"}:
            for tag in tags(n.text, n.reviews):
                if tag.review != "排除" and tag.name in query_topics:
                    topic_score += 2 if tag.review == "确认" else 1
        if topic_score or overlap:
            ranked.append((overlap + topic_score, n.session, n.first_at, n))
    for *_, n in sorted(ranked, reverse=True, key=lambda item: item[:-1]):
        if n.ref not in refs and append([raw_line(n)]):
            refs.add(n.ref)
    return "\n".join(pieces), refs
