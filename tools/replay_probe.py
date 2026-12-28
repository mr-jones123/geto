#!/usr/bin/env python3
"""Offline replay probe for Geto lookahead.

Measures whether replayed continuations from the current rendered prompt and committed
token IDs would save verification steps on recorded greedy writes.  No model runs here:
recorded token IDs are the oracle and each verification step is simulated against them.

Input is a JSON or JSONL trace.  A record carries prompt token IDs, generated token IDs and
a file path (HTML and CSS are reported separately).  UiBenchTest records add a ``calls``
list; failed writes (``ok: false``) are ignored.  A record whose ``source`` is not
``device`` is a retokenized proxy and is labelled as one in the report.

    python3 tools/replay_probe.py TRACE.jsonl [TRACE.jsonl ...] [--json]

Optional predictions: [{"pos": 12, "topk": [{"token": 7, "rank": 1}]}]. Positions count
prompt plus output IDs before the predicted token; ranks default to one-based list order.
Absent predictions supply no candidates. Memory columns show the largest final table per
request in each group (packed payload estimate, not Python heap usage).

Rows are the unit of work.  Serial decoding spends one row per committed token.  A chain
verification with ``R`` total rows (root plus ``R - 1`` draft rows) decodes its drafts in one
causal batch and then decodes the correction or bonus token; it commits up to ``R`` tokens
on a match while a mismatch wastes the rejected draft rows.  The report therefore shows
verification steps, rows spent, accepted drafts, tokens per row and accepted drafts per row
beside the serial baseline.
"""

from __future__ import annotations

import argparse
import heapq
import json
import sys
import time
from collections import OrderedDict, deque
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Iterable, Sequence

MODES = ("replay", "prediction", "hybrid")
MAX_SUFFIX = 16
MAX_ENTRIES = 65536
ROW_BUDGETS = (2, 4, 8, 16, 32)
FAMILIES = ("html", "css")


def family_for(path: str) -> str | None:
    lower = path.lower()
    if lower.endswith((".html", ".htm")):
        return "html"
    if lower.endswith(".css"):
        return "css"
    return None


@dataclass
class Record:
    """One recorded generation for a successful write."""

    path: str
    family: str
    prompt_ids: list[int]
    gen_ids: list[int]
    source: str = "device"
    predictions: list[dict[str, Any]] = field(default_factory=list)

    @property
    def proxy(self) -> bool:
        return self.source != "device"


@dataclass
class Candidate:
    draft: tuple[int, ...]
    match_len: int
    end_pos: int


@dataclass
class StepOutcome:
    commits: list[int]
    rows: int
    accepted: int
    rejected: int
    proposed: int = 0
    overlaps: int = 0


@dataclass
class StepResult:
    policy: str
    rows_budget: int
    tokens: int
    steps: int
    rows: int
    accepted_drafts: int
    rejected_rows: int
    reconstructed: list[int] = field(default_factory=list)
    table_entries: int = 0
    estimated_bytes: int = 0
    proposed_drafts: int = 0
    overlaps: int = 0
    lookup_ms: float = 0.0

    @property
    def steps_saved(self) -> int:
        return self.tokens - self.steps

    @property
    def tokens_per_row(self) -> float:
        return self.tokens / self.rows if self.rows else 0.0

    @property
    def accepted_per_row(self) -> float:
        return self.accepted_drafts / self.rows if self.rows else 0.0

    @property
    def committed_per_verification(self) -> float:
        return self.tokens / self.steps if self.steps else 0.0

    @property
    def accepted_ratio(self) -> float:
        return self.accepted_drafts / self.proposed_drafts if self.proposed_drafts else 0.0

    @property
    def unused_drafts(self) -> int:
        return self.proposed_drafts - self.accepted_drafts


@dataclass
class SummaryRow:
    family: str
    policy: str
    rows_budget: int
    records: int
    tokens: int
    steps: int
    steps_saved: int
    rows: int
    tokens_per_row: float
    accepted_drafts: int
    accepted_per_row: float
    rejected_rows: int
    table_entries: int
    estimated_bytes: int
    proposed_drafts: int = 0
    unused_drafts: int = 0
    committed_per_verification: float = 0.0
    accepted_ratio: float = 0.0
    overlaps: int = 0
    lookup_ms: float = 0.0


class SuffixAutomaton:
    """Suffix automaton with earliest end positions for exact longest-suffix replay.

    It is built over the whole recorded sequence; queries only accept occurrences ending at
    or before ``n - 2`` of the committed prefix of length ``n``, so unseen tokens cannot
    change a guess.  ``test_replay_probe.py`` checks that property against a brute-force
    reference.
    """

    KEEP_POSITIONS = 4

    def __init__(self) -> None:
        self.next: list[dict[int, int]] = [{}]
        self.link: list[int] = [-1]
        self.length: list[int] = [0]
        self.end_positions: list[list[int]] = [[]]
        self.prefix_state: list[int] = []
        self.last = 0
        self._up: list[list[int]] = []

    def extend(self, token: int, pos: int) -> int:
        cur = len(self.next)
        self.next.append({})
        self.length.append(self.length[self.last] + 1)
        self.link.append(0)
        self.end_positions.append([pos])
        p = self._attach(cur, token)
        if p != -1:
            self._resolve_link(cur, p, token)
        self.last = cur
        return cur

    def _attach(self, cur: int, token: int) -> int:
        p = self.last
        while p != -1 and token not in self.next[p]:
            self.next[p][token] = cur
            p = self.link[p]
        return p

    def _resolve_link(self, cur: int, p: int, token: int) -> None:
        q = self.next[p][token]
        if self.length[p] + 1 == self.length[q]:
            self.link[cur] = q
            return
        clone = len(self.next)
        self.next.append(dict(self.next[q]))
        self.length.append(self.length[p] + 1)
        self.link.append(self.link[q])
        self.end_positions.append([])
        p = self._redirect(p, token, q, clone)
        self.link[q] = clone
        self.link[cur] = clone

    def _redirect(self, p: int, token: int, q: int, clone: int) -> int:
        while p != -1 and self.next[p].get(token) == q:
            self.next[p][token] = clone
            p = self.link[p]
        return p

    def build(self, sequence: Sequence[int]) -> None:
        for pos, token in enumerate(sequence):
            self.prefix_state.append(self.extend(token, pos))
        order = sorted(range(len(self.next)), key=lambda v: self.length[v], reverse=True)
        for v in order:
            self._propagate(v)
        self._build_lifting()

    def _propagate(self, v: int) -> None:
        parent = self.link[v]
        if parent == -1 or not self.end_positions[v]:
            return
        merged = sorted(set(self.end_positions[parent]) | set(self.end_positions[v]))
        self.end_positions[parent] = merged[: self.KEEP_POSITIONS]

    def _build_lifting(self) -> None:
        count = len(self.next)
        self._up = [list(self.link)]
        for _ in range(1, max(1, count.bit_length())):
            prev = self._up[-1]
            self._up.append([prev[a] if a != -1 else -1 for a in prev])

    def _first_pos(self, state: int) -> int | None:
        positions = self.end_positions[state]
        return positions[0] if positions else None

    def _is_early(self, state: int, threshold: int) -> bool:
        if state <= 0 or self.length[state] <= 0:
            return False
        first = self._first_pos(state)
        return first is not None and first <= threshold

    def _longest_early_state(self, n: int) -> int:
        if n < 2:
            return -1
        threshold = n - 2
        state = self.prefix_state[n - 1]
        if self._is_early(state, threshold):
            return state
        current = self._climb(state, threshold)
        parent = self.link[current]
        return parent if self._is_early(parent, threshold) else -1

    def _climb(self, state: int, threshold: int) -> int:
        current = state
        for level in range(len(self._up) - 1, -1, -1):
            ancestor = self._up[level][current]
            if ancestor == -1:
                continue
            first = self._first_pos(ancestor)
            if first is not None and first > threshold:
                current = ancestor
        return current

    def _continuations(self, state: int, sequence: Sequence[int], n: int, max_drafts: int) -> list[Candidate]:
        threshold = n - 2
        out: list[Candidate] = []
        for pos in self.end_positions[state]:
            start = pos + 1
            if pos > threshold or start >= n:
                continue
            draft = tuple(sequence[start : min(n, start + max_drafts)])
            if draft:
                out.append(Candidate(draft, min(n, self.length[state]), pos))
        return out

    def candidates(self, sequence: Sequence[int], n: int, max_drafts: int, limit: int = 8) -> list[Candidate]:
        state = self._longest_early_state(n)
        if state == -1 or max_drafts <= 0:
            return []
        out: list[Candidate] = []
        seen: set[tuple[int, ...]] = set()
        visited = 0
        while state > 0 and visited < limit * 4 and len(out) < limit:
            visited += 1
            for cand in self._continuations(state, sequence, n, max_drafts):
                if cand.draft not in seen:
                    seen.add(cand.draft)
                    out.append(cand)
            if len(out) >= limit:
                break
            state = self.link[state]
        out.sort(key=lambda c: (-c.match_len, c.end_pos, c.draft))
        return out


Bucket = tuple[str, int, int | None]
Suffix = tuple[int, ...]
TopK = tuple[tuple[int, int], ...]


@dataclass
class Entry:
    replay: int | None = None
    prediction: TopK = ()


@dataclass
class Counts:
    hits: int = 0
    trials: int = 0

    @property
    def rate(self) -> float:
        return (self.hits + 1) / (self.trials + 2)


@dataclass(frozen=True)
class Draft:
    path: Suffix
    score: float
    buckets: frozenset[Bucket]


def _ranked(items: list[dict[str, Any]]) -> TopK:
    pairs = tuple((int(item["token"]), int(item.get("rank", i))) for i, item in enumerate(items, 1))
    if any(not 1 <= rank <= len(items) for _, rank in pairs):
        raise ValueError("prediction rank outside 1..k")
    return pairs


class LookaheadTable:
    """One request. Replace each source with its latest observation, evict least recently written keys."""

    def __init__(self, mode: str = "replay", max_suffix: int = MAX_SUFFIX, max_entries: int = MAX_ENTRIES):
        if mode not in MODES or min(max_suffix, max_entries) < 1:
            raise ValueError("expected a known mode and positive suffix and entry limits")
        self.mode = mode
        self.max_suffix = max_suffix
        self.max_entries = max_entries
        self.entries: OrderedDict[Suffix, Entry] = OrderedDict()
        self.counts: dict[Bucket, Counts] = {}
        self.context: deque[int] = deque(maxlen=max_suffix)

    @property
    def estimated_bytes(self) -> int:
        """Packed payload only: 32-bit key IDs, replay slot, k and token/rank pairs."""
        return sum(4 * (len(key) + 2 + 2 * len(entry.prediction)) for key, entry in self.entries.items())

    def commit(self, token: int, topk: TopK = ()) -> None:
        """Publish S[:pos] -> token and its optional snapshot only on commit."""
        context = tuple(self.context)
        self.context.append(token)
        if self.mode == "prediction" and not topk:
            return
        for length in range(min(len(context), self.max_entries), 0, -1):
            key = context[-length:]
            entry = self.entries.setdefault(key, Entry())
            self.entries.move_to_end(key)
            if self.mode != "prediction":
                entry.replay = token
            if self.mode != "replay" and topk:
                entry.prediction = topk
            if len(self.entries) > self.max_entries:
                self.entries.popitem(last=False)

    def _matches(self, context: Suffix) -> Iterable[tuple[int, Bucket]]:
        replay = self.mode != "prediction"
        prediction = self.mode != "replay"
        for length in range(min(self.max_suffix, len(context)), 0, -1):
            entry = self.entries.get(context[-length:])
            if entry is None:
                continue
            if replay and entry.replay is not None:
                yield entry.replay, ("replay", length, None)
                replay = False
            if prediction and entry.prediction:
                for token, rank in entry.prediction:
                    yield token, ("prediction", length, rank)
                prediction = False
            if not replay and not prediction:
                break

    def children(self, parent: Draft) -> Iterable[Draft]:
        labels: dict[int, set[Bucket]] = {}
        for token, bucket in self._matches(tuple(self.context) + parent.path):
            labels.setdefault(token, set()).add(bucket)
        for token, buckets in labels.items():
            rate = max(self.counts[b].rate if b in self.counts else 0.5 for b in buckets)
            yield Draft(parent.path + (token,), parent.score * rate, frozenset(buckets))

    def draft(self, policy: str, rows_budget: int) -> list[Draft]:
        if policy not in ("chain", "tree"):
            raise ValueError(f"unknown policy: {policy}")
        parent = Draft((), 1.0, frozenset())
        frontier: list[tuple[float, int, Suffix, Draft]] = []
        nodes: list[Draft] = []
        for _ in range(rows_budget - 1):
            # Each parent expands once and children are unique by token, hence by path.
            for child in self.children(parent):
                heapq.heappush(frontier, (-child.score, child.path[-1], child.path, child))
            if not frontier:
                break
            parent = heapq.heappop(frontier)[-1]
            nodes.append(parent)
            if policy == "chain":
                frontier.clear()
        return nodes

    def _count_siblings(self, nodes: list[Draft], path: Suffix, target: int) -> Draft | None:
        matched: Draft | None = None
        for node in nodes:
            hit = node.path[-1] == target
            if hit:
                matched = node
            for bucket in node.buckets:
                counts = self.counts.setdefault(bucket, Counts())
                counts.trials += 1
                counts.hits += int(hit)
        return matched

    def verify(self, nodes: list[Draft], oracle: Sequence[int], start: int) -> StepOutcome:
        siblings: dict[Suffix, list[Draft]] = {}
        for node in nodes:
            siblings.setdefault(node.path[:-1], []).append(node)
        path: Suffix = ()
        commits: list[int] = []
        while start + len(path) < len(oracle):
            target = oracle[start + len(path)]
            matched = self._count_siblings(siblings.get(path, []), path, target)
            if matched is None:
                commits.append(target)
                break
            path = matched.path
            commits.append(path[-1])
        accepted = len(path)
        rejected = len(nodes) - accepted if accepted else 0
        overlaps = sum(1 for node in nodes if len({b[0] for b in node.buckets}) > 1)
        return StepOutcome(commits, len(commits) + rejected, accepted, rejected, len(nodes), overlaps)


def simulate(
    record: Record, policy: str, rows_budget: int, mode: str = "replay",
    max_suffix: int = MAX_SUFFIX, max_entries: int = MAX_ENTRIES,
) -> StepResult:
    oracle = record.gen_ids
    total = len(oracle)
    if policy == "serial":
        return StepResult("serial", 1, total, total, total, 0, 0, list(oracle))
    table = LookaheadTable(mode, max_suffix, max_entries)
    snapshots = {} if mode == "replay" else {int(x["pos"]): x["topk"] for x in record.predictions}

    def publish(tokens: Sequence[int], start: int) -> None:
        for pos, token in enumerate(tokens, start):
            table.commit(token, _ranked(snapshots[pos]) if pos in snapshots else ())

    publish(record.prompt_ids, 0)
    result = StepResult(policy, rows_budget, total, 0, 0, 0, 0)
    while len(result.reconstructed) < total:
        emitted = len(result.reconstructed)
        # Preserve L1's end-of-trace cap; never inspect future token values while drafting.
        started = time.perf_counter_ns()
        nodes = table.draft(policy, min(rows_budget, total - emitted + 1))
        elapsed_ms = (time.perf_counter_ns() - started) / 1_000_000.0
        result.lookup_ms += elapsed_ms
        outcome = table.verify(nodes, oracle, emitted)
        publish(outcome.commits, len(record.prompt_ids) + emitted)
        result.reconstructed.extend(outcome.commits)
        result.steps += 1
        result.rows += outcome.rows
        result.accepted_drafts += outcome.accepted
        result.rejected_rows += outcome.rejected
        result.proposed_drafts += outcome.proposed
        result.overlaps += outcome.overlaps
    if result.reconstructed != oracle:
        raise AssertionError(f"reconstruction diverged for {record.path}")
    result.table_entries = len(table.entries)
    result.estimated_bytes = table.estimated_bytes
    return result


def _ratio(numerator: float, denominator: float) -> float:
    return numerator / denominator if denominator else 0.0


def _max_attr(results: list[StepResult], name: str) -> int:
    return int(max((getattr(r, name) for r in results), default=0))


def _aggregate(policy: str, rows_budget: int, family: str, results: list[StepResult]) -> SummaryRow:
    tokens = sum(r.tokens for r in results)
    steps = sum(r.steps for r in results)
    rows = sum(r.rows for r in results)
    accepted = sum(r.accepted_drafts for r in results)
    rejected = sum(r.rejected_rows for r in results)
    proposed = sum(r.proposed_drafts for r in results)
    overlaps = sum(r.overlaps for r in results)
    return SummaryRow(
        family=family,
        policy=policy,
        rows_budget=rows_budget,
        records=len(results),
        tokens=tokens,
        steps=steps,
        steps_saved=tokens - steps,
        rows=rows,
        tokens_per_row=_ratio(tokens, rows),
        accepted_drafts=accepted,
        accepted_per_row=_ratio(accepted, rows),
        rejected_rows=rejected,
        table_entries=_max_attr(results, "table_entries"),
        estimated_bytes=_max_attr(results, "estimated_bytes"),
        proposed_drafts=proposed,
        unused_drafts=proposed - accepted,
        committed_per_verification=_ratio(tokens, steps),
        accepted_ratio=_ratio(accepted, proposed),
        overlaps=overlaps,
        lookup_ms=sum(r.lookup_ms for r in results),
    )


def _best_saved(entries: list[SummaryRow], policy: str, tokens: int) -> int:
    matching = [e for e in entries if e.policy == policy and e.records]
    if not matching:
        return 0
    best = min(matching, key=lambda e: e.steps)
    return tokens - best.steps


def _family_analysis(
    family: str, records: list[Record], row_budgets: Sequence[int], mode: str, max_suffix: int, max_entries: int,
) -> tuple[list[SummaryRow], dict[str, Any]]:
    serial = _aggregate("serial", 1, family, [simulate(r, "serial", 2) for r in records])
    entries = [serial]
    for budget in row_budgets:
        for policy in ("chain", "tree"):
            results = [simulate(r, policy, budget, mode, max_suffix, max_entries) for r in records]
            entries.append(_aggregate(policy, budget, family, results))
    info = {
        "records": len(records),
        "proxy_records": sum(1 for r in records if r.proxy),
        "tokens": serial.tokens,
        "serial_steps": serial.steps,
        "best_chain_steps_saved": _best_saved(entries, "chain", serial.tokens),
        "best_tree_steps_saved": _best_saved(entries, "tree", serial.tokens),
        "results": [e.__dict__ for e in entries],
    }
    return entries, info


def analyze(
    records: Iterable[Record], row_budgets: Sequence[int] = ROW_BUDGETS, mode: str = "replay",
    max_suffix: int = MAX_SUFFIX, max_entries: int = MAX_ENTRIES,
) -> dict[str, Any]:
    grouped: dict[str, list[Record]] = {family: [] for family in FAMILIES}
    skipped = 0
    for record in records:
        family = record.family or family_for(record.path)
        if family is None:
            skipped += 1
            continue
        record.family = family
        grouped.setdefault(family, []).append(record)
    order = [f for f in FAMILIES if grouped.get(f)] + [f for f in grouped if f not in FAMILIES]
    summaries: list[SummaryRow] = []
    families: dict[str, Any] = {}
    for family in order:
        entries, info = _family_analysis(family, grouped[family], row_budgets, mode, max_suffix, max_entries)
        summaries.extend(entries)
        families[family] = info
    return {"mode": mode, "max_suffix": max_suffix, "max_entries": max_entries,
            "families": families, "summaries": summaries, "skipped_records": skipped, "row_budgets": list(row_budgets)}


def format_table(analysis: dict[str, Any]) -> str:
    header = (
        f"{'family':<12} {'policy':<6} {'rows_budget':>11} {'records':>7} {'tokens':>7} "
        f"{'steps':>7} {'steps_saved':>11} {'rows':>7} {'tok/row':>8} "
        f"{'committed/ver':>13} {'accepted':>8} {'acc/row':>8} {'proposed':>8} {'acc/prop':>8} "
        f"{'unused':>7} {'rejected':>8} {'overlap':>7} {'entries':>8} {'est_bytes':>10} {'lookup_ms':>9}"
    )
    lines = [header]
    for row in analysis["summaries"]:
        budget = "-" if row.policy == "serial" else str(row.rows_budget)
        lines.append(
            f"{row.family:<12} {row.policy:<6} {budget:>11} {row.records:>7} {row.tokens:>7} "
            f"{row.steps:>7} {row.steps_saved:>11} {row.rows:>7} {row.tokens_per_row:>8.3f} "
            f"{row.committed_per_verification:>13.3f} {row.accepted_drafts:>8} {row.accepted_per_row:>8.3f} "
            f"{row.proposed_drafts:>8} {row.accepted_ratio:>8.3f} {row.unused_drafts:>7} {row.rejected_rows:>8} "
            f"{row.overlaps:>7} {row.table_entries:>8} {row.estimated_bytes:>10} "
            f"{row.lookup_ms:>9.3f}"
        )
    lines.append(f"mode={analysis['mode']} max_suffix={analysis['max_suffix']} max_entries={analysis['max_entries']}")
    for family, info in analysis["families"].items():
        if info["records"]:
            lines.append(
                f"{family}: records={info['records']} proxy_records={info['proxy_records']} "
                f"chain_saves_steps={info['best_chain_steps_saved']} tree_saves_steps={info['best_tree_steps_saved']}"
            )
    if analysis["skipped_records"]:
        lines.append(f"skipped_records={analysis['skipped_records']}")
    return "\n".join(lines)


def _parse_items(text: str) -> list[dict[str, Any]]:
    stripped = text.strip()
    if not stripped:
        return []
    if stripped.startswith("["):
        return list(json.loads(stripped))
    if stripped.startswith("{") and stripped.count("\n") == 0:
        return [json.loads(stripped)]
    if stripped.startswith("{"):
        try:
            return [json.loads(stripped)]
        except json.JSONDecodeError:
            pass
    return [json.loads(line) for line in stripped.splitlines() if line.strip()]


def _write_call(item: dict[str, Any]) -> tuple[str | None, bool | None]:
    calls = item.get("calls")
    if not isinstance(calls, list):
        return None, None
    for call in calls:
        if isinstance(call, dict) and call.get("name") == "write_file":
            return str(call.get("path") or ""), bool(call.get("ok", True))
    return None, None


def _extract_path(item: dict[str, Any]) -> str | None:
    path = str(item.get("path") or item.get("file") or "")
    if path:
        return path
    call_path, _ = _write_call(item)
    return call_path or None


def _write_failed(item: dict[str, Any]) -> bool:
    _, call_ok = _write_call(item)
    return item.get("write_ok") is False or call_ok is False


def _resolved_family(item: dict[str, Any], path: str | None) -> str:
    explicit = str(item.get("family") or "")
    if explicit:
        return explicit
    if not path:
        return ""
    return family_for(path) or ""


def _record_from_item(item: dict[str, Any]) -> Record | None:
    gen_ids = item.get("gen_ids")
    path = _extract_path(item)
    family = _resolved_family(item, path)
    if gen_ids is None or not family or _write_failed(item):
        return None
    return Record(
        path=path or family,
        family=family,
        prompt_ids=[int(x) for x in item.get("prompt_ids") or []],
        gen_ids=[int(x) for x in gen_ids],
        predictions=item.get("predictions", []),
        source=str(item.get("source") or "device"),
    )


def load_trace(path: Path | str) -> list[Record]:
    records: list[Record] = []
    for item in _parse_items(Path(path).read_text()):
        record = _record_from_item(item)
        if record is not None:
            records.append(record)
    return records


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("traces", nargs="+", help="trace JSON or JSONL files")
    parser.add_argument("--json", action="store_true", help="print the analysis as JSON")
    parser.add_argument("--mode", choices=MODES, default="replay")
    parser.add_argument("--max-suffix", type=int, default=MAX_SUFFIX)
    parser.add_argument("--max-entries", type=int, default=MAX_ENTRIES)
    args = parser.parse_args(argv)
    if min(args.max_suffix, args.max_entries) < 1:
        parser.error("--max-suffix and --max-entries must be positive")
    records: list[Record] = []
    for trace in args.traces:
        records.extend(load_trace(trace))
    analysis = analyze(records, mode=args.mode, max_suffix=args.max_suffix, max_entries=args.max_entries)
    if args.json:
        print(json.dumps(analysis, indent=2, default=lambda o: o.__dict__))
    else:
        print(format_table(analysis))
    return 0


if __name__ == "__main__":
    sys.exit(main())
