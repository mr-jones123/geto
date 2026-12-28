#!/usr/bin/env python3
"""Unit tests for tools/replay_probe.py (stdlib unittest)."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import replay_probe as rp  # noqa: E402


def naive_candidates(sequence: list[int], n: int, max_drafts: int) -> list[tuple[int, ...]]:
    """Brute-force reference: longest suffix of sequence[:n] with an earlier continuation."""
    if n < 2 or max_drafts <= 0:
        return []
    found_any: list[tuple[int, int, tuple[int, ...]]] = []
    for length in range(n - 1, 0, -1):
        suffix = tuple(sequence[n - length : n])
        matches = [
            (length, start + length, tuple(sequence[start + length : min(n, start + length + max_drafts)]))
            for start in range(0, n - length)
            if tuple(sequence[start : start + length]) == suffix
        ]
        matches = [m for m in matches if m[2]]
        if matches:
            found_any = matches
            break
    found_any.sort(key=lambda item: (-item[0], item[1], item[2]))
    out: list[tuple[int, ...]] = []
    for _, _, draft in found_any:
        if draft not in out:
            out.append(draft)
    return out


class SuffixAutomatonTest(unittest.TestCase):
    def test_longest_suffix_matches_bruteforce(self) -> None:
        cases = [
            [1, 2, 3, 1, 2, 3, 4],
            [4, 4, 4, 4, 4, 4],
            [1, 2, 1, 2, 1, 2, 1],
            [1, 2, 3, 4, 5, 6, 7],
            [7, 1, 2, 3, 7, 1, 2, 9],
            ([1, 2, 3, 4] * 6) + [1, 2],
        ]
        for seq in cases:
            sam = rp.SuffixAutomaton()
            sam.build(seq)
            for n in range(2, len(seq) + 1):
                got = [tuple(c.draft) for c in sam.candidates(seq, n, 3, limit=8)]
                want = naive_candidates(seq, n, 3)
                self.assertEqual(got[:1], want[:1], msg=f"seq={seq} n={n} got={got} want={want}")

    def test_future_tokens_do_not_change_guesses(self) -> None:
        prompt = [10, 11, 12, 10, 11, 12, 20, 21]
        prefix = [30, 31, 32]
        seq_a = prompt + prefix + [10, 11, 12, 99, 98, 97]
        seq_b = prompt + prefix + [10, 11, 12, 55, 56, 57, 58]
        sam_a = rp.SuffixAutomaton()
        sam_a.build(seq_a)
        sam_b = rp.SuffixAutomaton()
        sam_b.build(seq_b)
        for n in range(len(prompt) + 1, len(prompt) + len(prefix) + 1):
            got_a = [tuple(c.draft) for c in sam_a.candidates(seq_a, n, 4)]
            got_b = [tuple(c.draft) for c in sam_b.candidates(seq_b, n, 4)]
            self.assertEqual(got_a, got_b, msg=f"future tokens leaked at n={n}")

    def test_no_match_returns_empty(self) -> None:
        seq = [1, 2, 3, 4, 5]
        sam = rp.SuffixAutomaton()
        sam.build(seq)
        self.assertEqual(sam.candidates(seq, len(seq), 4), [])


class LookaheadTableTest(unittest.TestCase):
    def test_hybrid_independent_lengths_and_overlap(self) -> None:
        table = rp.LookaheadTable("hybrid")
        table.commit(2)
        table.commit(5, ((7, 1), (3, 2), (3, 2)))
        for token in (1, 2, 3, 1, 2):
            table.commit(token)
        replay = ("replay", 2, None)
        prediction = ("prediction", 1, 2)
        table.counts[prediction] = rp.Counts(2, 2)
        nodes = table.draft("tree", 3)
        self.assertEqual(nodes[0], rp.Draft((3,), 0.75, frozenset({replay, prediction})))
        self.assertEqual(nodes[1].path, (7,))
        first = table.verify(nodes, [3, 9], 0)
        self.assertEqual((first.commits, first.rows, first.accepted, first.rejected, first.proposed, first.overlaps), ([3, 9], 3, 1, 1, 2, 1))
        self.assertEqual(table.counts[replay], rp.Counts(1, 1))
        self.assertEqual(table.counts[prediction], rp.Counts(3, 3))
        self.assertEqual(table.counts["prediction", 1, 1], rp.Counts(0, 1))

    def test_unseen_and_latest_replay(self) -> None:
        table = rp.LookaheadTable()
        for token in (1, 2, 1, 3):
            table.commit(token)
        self.assertEqual(table.draft("chain", 4), [])
        table.commit(1)
        self.assertEqual(table.draft("chain", 2)[0].path, (3,))

    def test_best_first_and_reached_parents_only(self) -> None:
        table = rp.LookaheadTable("prediction")
        table.commit(1)
        table.commit(2, ((9, 1), (2, 2)))
        table.commit(1, ((4, 1),))
        table.commit(2)
        table.commit(1)
        nodes = table.draft("tree", 4)
        self.assertEqual([n.path for n in nodes], [(2,), (9,), (2, 4)])
        self.assertEqual(nodes[-1].score, 0.25)
        self.assertEqual([n.path for n in table.draft("chain", 3)], [(2,), (2, 4)])
        descendant = ("prediction", 2, 1)
        missed = table.verify(nodes, [8, 4], 0)
        self.assertEqual((missed.commits, missed.rows, missed.accepted, missed.rejected, missed.proposed, missed.overlaps), ([8], 1, 0, 0, 3, 0))
        self.assertNotIn(descendant, table.counts)
        partial = table.verify(nodes, [9, 4], 0)
        self.assertEqual((partial.commits, partial.rows, partial.accepted, partial.rejected, partial.proposed, partial.overlaps), ([9, 4], 4, 1, 2, 3, 0))
        self.assertNotIn(descendant, table.counts)
        table.verify(nodes, [2, 5], 0)
        self.assertEqual(table.counts[descendant], rp.Counts(0, 1))

    def test_future_snapshots_and_publication_after_commit(self) -> None:
        for future in (1, 8):
            rec = rp.Record("x.css", "css", [1], [1, 1, 1], predictions=[
                {"pos": 1, "topk": [{"token": 1}]},
                {"pos": 2, "topk": [{"token": future}]},
            ])
            # First step has no prediction. At n=2 only snapshot 1 can be used,
            # even for the second edge whose context matches snapshot 2 exactly.
            result = rp.simulate(rec, "chain", 4, mode="prediction")
            self.assertEqual((result.steps, result.accepted_drafts), (2, 2))

    def test_trace_order_ranks_and_probability_ignored(self) -> None:
        item = {"path": "x.css", "prompt_ids": [1, 2, 1], "gen_ids": [3],
                "predictions": [{"pos": 1, "topk": [{"token": 3, "prob": 0.01}, {"token": 4, "rank": 2}]}]}
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "trace.json"
            path.write_text(json.dumps(item))
            rec, = rp.load_trace(path)
        self.assertEqual(rp.simulate(rec, "chain", 2, "prediction").accepted_drafts, 1)
        self.assertEqual(rp.simulate(rec, "chain", 2).accepted_drafts, 0)

    def test_capacity_and_memory(self) -> None:
        rec = rp.Record("x.css", "css", [1, 2, 3, 4], [5, 6])
        table = rp.LookaheadTable(max_suffix=2, max_entries=3)
        for token in rec.prompt_ids + rec.gen_ids:
            table.commit(token)
            self.assertLessEqual(len(table.entries), 3)
        self.assertEqual(list(table.entries), [(4,), (4, 5), (5,)])
        analysis = rp.analyze([rec], [2], max_suffix=2, max_entries=3)
        self.assertEqual(analysis["mode"], "replay")
        row = analysis["families"]["css"]["results"][1]
        self.assertEqual((row["table_entries"], row["estimated_bytes"]), (3, 40))

    def test_all_modes_reconstruct_tool_boundary_and_eos(self) -> None:
        block = [900, 901, 902, 10]
        snapshots = [{"pos": i, "topk": [{"token": token}]} for i, token in enumerate(block, 4)]
        for gen, accepted in ((block, 4), (block + [900, 99], 5), ([999], 0), (block + [999], 4)):
            rec = rp.Record("x.css", "css", block * 2, gen, predictions=snapshots)
            for mode in rp.MODES:
                for policy in ("tree", "chain"):
                    result = rp.simulate(rec, policy, 8, mode)
                    self.assertEqual(result.reconstructed, gen)
                    self.assertEqual(result.rows, len(gen) + result.rejected_rows)
                    self.assertEqual(result.accepted_drafts, accepted)


class SimulationTest(unittest.TestCase):
    def assert_policies_reconstruct(self, record: rp.Record, policies: tuple[str, ...]) -> None:
        for policy in policies:
            for budget in rp.ROW_BUDGETS:
                result = rp.simulate(record, policy, budget)
                self.assertEqual(result.reconstructed, record.gen_ids, msg=f"{policy}/{budget}")
                self.assertEqual(result.tokens, len(record.gen_ids))
                self.assertGreaterEqual(result.rows, result.tokens - 1)

    def test_exact_reconstruction_on_miss_partial_full_and_eos(self) -> None:
        prompt = [1, 2, 3, 4, 5, 1, 2, 3, 4, 5]
        gen = [1, 2, 3, 4, 5, 1, 2, 9, 8, 7, 6]
        self.assert_policies_reconstruct(rp.Record("index.html", "html", prompt, gen), ("chain", "tree"))
        tail = rp.Record("x.css", "css", [7, 8, 9, 7, 8, 9], [7, 8, 9])
        self.assert_policies_reconstruct(tail, ("chain", "tree"))

    def test_chain_saves_steps_and_reports_rows_and_drafts(self) -> None:
        block = [10, 11, 12, 13, 14, 15, 16, 17]
        rec = rp.Record("index.html", "html", block * 2 + [99], block * 3)
        serial = rp.simulate(rec, "serial", 2)
        chain = rp.simulate(rec, "chain", 8)
        self.assertLess(chain.steps, serial.steps)
        self.assertGreater(chain.steps_saved, 0)
        self.assertGreater(chain.accepted_drafts, 0)
        self.assertGreaterEqual(chain.rows, chain.tokens)
        self.assertLessEqual(chain.tokens_per_row, 1.0)
        self.assertAlmostEqual(chain.accepted_per_row, chain.accepted_drafts / chain.rows)

    def test_miss_commits_one_and_does_not_decode_draft_rows(self) -> None:
        rec = rp.Record("x.css", "css", [1, 2, 3, 1, 2, 3], [9, 8])
        outcome = rp.simulate(rec, "chain", 8)
        self.assertEqual((outcome.steps, outcome.rows, outcome.accepted_drafts), (2, 2, 0))
        self.assertEqual(outcome.rejected_rows, 0)

    def test_partial_match_counts_rejected_rows(self) -> None:
        rec = rp.Record("index.html", "html", [1, 2, 3, 4, 5, 1, 2, 3, 4, 5], [1, 2, 99])
        outcome = rp.simulate(rec, "chain", 8)
        self.assertEqual(outcome.accepted_drafts, 2)
        self.assertEqual(outcome.steps, 1)
        self.assertEqual((outcome.rows, outcome.tokens, outcome.rejected_rows), (4, 3, 1))

    def test_tool_boundary_tokens_reconstruct(self) -> None:
        # Special-token ids stand in for a tool call marker; replay must not cross a miss.
        marker, name_tok, arg_tok = 900, 901, 902
        prompt = [marker, name_tok, arg_tok, 10, 11, 12, marker, name_tok]
        gen = [arg_tok, 10, 11, 12, marker, name_tok, 999, 13]
        trace = rp.Record("index.html", "html", prompt, gen)
        self.assert_policies_reconstruct(trace, ("chain", "tree"))

    def test_tree_can_cover_alternative_branch(self) -> None:
        prompt = [50, 1, 2, 10, 10, 10, 51, 1, 2, 20, 20, 20, 52, 1, 2]
        rec = rp.Record("index.html", "html", prompt, [20, 20, 20])
        chain = rp.simulate(rec, "chain", 8)
        tree = rp.simulate(rec, "tree", 8)
        self.assertEqual(chain.reconstructed, rec.gen_ids)
        self.assertEqual(tree.reconstructed, rec.gen_ids)
        self.assertLessEqual(chain.steps, 3)
        self.assertGreaterEqual(tree.rows, 1)

    def test_analyze_separates_html_css_and_labels_proxies(self) -> None:
        html = rp.Record("index.html", "html", [1, 2, 1, 2], [1, 2])
        css = rp.Record("styles.css", "css", [3, 4, 3, 4], [3, 4], source="retokenized-proxy")
        other = rp.Record("app.js", "other", [5, 6], [5])
        analysis = rp.analyze([html, css, other])
        self.assertEqual(analysis["families"]["html"]["records"], 1)
        self.assertEqual(analysis["families"]["css"]["records"], 1)
        self.assertEqual(analysis["families"]["css"]["proxy_records"], 1)
        self.assertEqual(analysis["skipped_records"], 0)
        self.assertEqual(analysis["families"]["other"]["records"], 1)
        for family in rp.FAMILIES:
            results = analysis["families"][family]["results"]
            policies = {(r["policy"], r["rows_budget"]) for r in results}
            expected = {("serial", 1)} | {("chain", b) for b in rp.ROW_BUDGETS} | {("tree", b) for b in rp.ROW_BUDGETS}
            self.assertEqual(policies, expected)
            for row in results:
                self.assertIn("tokens_per_row", row)
                self.assertIn("accepted_per_row", row)
                self.assertIn("accepted_drafts", row)

    def test_load_trace_filters_failed_writes_and_handles_jsonl(self) -> None:
        items = [
            {
                "prompt_ids": [1, 2, 1, 2],
                "gen_ids": [1, 2],
                "calls": [{"name": "write_file", "path": "index.html", "ok": True}],
            },
            {
                "prompt_ids": [1],
                "gen_ids": [2],
                "calls": [{"name": "write_file", "path": "broken.css", "ok": False}],
            },
            {"prompt_ids": [1], "gen_ids": [2], "path": "styles.css", "source": "retokenized-proxy"},
            {"prompt_ids": [1], "gen_ids": [2], "path": "app.js"},
        ]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "trace.jsonl"
            path.write_text("\n".join(json.dumps(x) for x in items))
            records = rp.load_trace(path)
        self.assertEqual([r.path for r in records], ["index.html", "styles.css"])
        self.assertEqual([r.proxy for r in records], [False, True])

    def test_report_includes_serial_baseline_and_accounting(self) -> None:
        rec = rp.Record("index.html", "html", [1, 2, 3, 1, 2, 3], [1, 2, 3])
        table = rp.format_table(rp.analyze([rec]))
        for token in ("tok/row", "acc/row", "serial", "chain", "tree"):
            self.assertIn(token, table)


if __name__ == "__main__":
    unittest.main()
