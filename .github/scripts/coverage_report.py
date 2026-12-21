"""Coverage reporting, PR changed-lines coverage publisher, and SVG badge generator for simpleJconfig.

Reads JaCoCo aggregate XML (e.g. ``simpleJconfig-examples/target/site/jacoco-aggregate/jacoco.xml``)
using Python 3's standard library only (zero external dependencies).

Subcommands:
    summary         Print a Markdown coverage summary (and optionally append to $GITHUB_STEP_SUMMARY
                    and emit GitHub Actions warning annotations for uncovered changed lines).
    pr-description  Upsert a coverage summary block into a pull request description between
                    ``<!-- coverage-numbers:begin -->`` and ``<!-- coverage-numbers:end -->``.
    badge           Render a Shields-style flat SVG coverage badge to ``--output``.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import urllib.request
import xml.etree.ElementTree as ET
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import Any

BEGIN = "<!-- coverage-numbers:begin -->"
END = "<!-- coverage-numbers:end -->"
_BLOCK = re.compile(rf"^{re.escape(BEGIN)}\n.*?^{re.escape(END)}$", re.MULTILINE | re.DOTALL)
_HUNK = re.compile(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")
_API_VERSION = "2022-11-28"

# Production source roots in this reactor, used to resolve JaCoCo package/file names to repo paths.
DEFAULT_SOURCE_ROOTS = (
    "simpleJconfig-minimal/src/main/java",
    "simpleJconfig-processor/src/main/java",
)


@dataclass(frozen=True)
class FileCoverage:
    """Line and branch coverage for a single Java source file."""

    repo_path: str
    covered_lines: frozenset[int]
    missed_lines: frozenset[int]
    covered_branches: int
    missed_branches: int

    @property
    def measured_lines(self) -> frozenset[int]:
        return self.covered_lines | self.missed_lines


@dataclass(frozen=True)
class OverallCoverage:
    """Aggregate coverage across all production modules."""

    covered_lines: int
    missed_lines: int
    covered_branches: int
    missed_branches: int
    files: Mapping[str, FileCoverage]

    @property
    def total_lines(self) -> int:
        return self.covered_lines + self.missed_lines

    @property
    def line_percent(self) -> float:
        return 100.0 if self.total_lines == 0 else (100.0 * self.covered_lines / self.total_lines)

    @property
    def total_branches(self) -> int:
        return self.covered_branches + self.missed_branches

    @property
    def branch_percent(self) -> float:
        return 100.0 if self.total_branches == 0 else (100.0 * self.covered_branches / self.total_branches)


@dataclass(frozen=True)
class FileDiffCoverage:
    """Changed-line coverage for a single file touched by a PR."""

    repo_path: str
    covered_lines: tuple[int, ...]
    uncovered_lines: tuple[int, ...]

    @property
    def total_measured(self) -> int:
        return len(self.covered_lines) + len(self.uncovered_lines)


@dataclass(frozen=True)
class DiffCoverage:
    """Changed-line coverage across an entire pull request."""

    covered: int
    uncovered: int
    files: tuple[FileDiffCoverage, ...]

    @property
    def total(self) -> int:
        return self.covered + self.uncovered

    @property
    def percent(self) -> float:
        return 100.0 if self.total == 0 else (100.0 * self.covered / self.total)


def _resolve_repo_path(pkg_name: str, source_file: str, repo_root: Path, source_roots: tuple[str, ...]) -> str:
    rel = f"{pkg_name}/{source_file}" if pkg_name else source_file
    for root in source_roots:
        candidate = f"{root}/{rel}"
        if (repo_root / candidate).is_file():
            return candidate
    return rel


def parse_jacoco_xml(
    xml_path: Path,
    repo_root: Path,
    source_roots: tuple[str, ...] = DEFAULT_SOURCE_ROOTS,
) -> OverallCoverage:
    """Parse a JaCoCo XML report (single-module or aggregate) into structured coverage data."""
    root = ET.parse(xml_path).getroot()
    files: dict[str, FileCoverage] = {}

    for pkg in root.findall(".//package"):
        pkg_name = pkg.attrib.get("name", "")
        for sf in pkg.findall("sourcefile"):
            sf_name = sf.attrib["name"]
            repo_path = _resolve_repo_path(pkg_name, sf_name, repo_root, source_roots)
            covered: set[int] = set()
            missed: set[int] = set()
            cb_total = 0
            mb_total = 0
            for line in sf.findall("line"):
                nr = int(line.attrib["nr"])
                ci = int(line.attrib.get("ci", "0"))
                mi = int(line.attrib.get("mi", "0"))
                cb = int(line.attrib.get("cb", "0"))
                mb = int(line.attrib.get("mb", "0"))
                cb_total += cb
                mb_total += mb
                if ci > 0:
                    covered.add(nr)
                elif mi > 0:
                    missed.add(nr)
            if repo_path in files:
                prev = files[repo_path]
                merged_cov = prev.covered_lines | covered
                merged_miss = (prev.missed_lines | missed) - merged_cov
                files[repo_path] = FileCoverage(
                    repo_path=repo_path,
                    covered_lines=merged_cov,
                    missed_lines=merged_miss,
                    covered_branches=max(prev.covered_branches, cb_total),
                    missed_branches=min(prev.missed_branches, mb_total),
                )
            else:
                files[repo_path] = FileCoverage(
                    repo_path=repo_path,
                    covered_lines=frozenset(covered),
                    missed_lines=frozenset(missed),
                    covered_branches=cb_total,
                    missed_branches=mb_total,
                )

    total_cov = sum(len(f.covered_lines) for f in files.values())
    total_miss = sum(len(f.missed_lines) for f in files.values())
    total_cb = sum(f.covered_branches for f in files.values())
    total_mb = sum(f.missed_branches for f in files.values())
    return OverallCoverage(
        covered_lines=total_cov,
        missed_lines=total_miss,
        covered_branches=total_cb,
        missed_branches=total_mb,
        files=files,
    )


def parse_git_diff_added_lines(diff_text: str) -> dict[str, set[int]]:
    """Parse ``git diff -U0`` output into ``{repo_path: {added_or_modified_line_numbers}}``."""
    changed: dict[str, set[int]] = {}
    current_file: str | None = None

    for raw_line in diff_text.splitlines():
        if raw_line.startswith("+++ "):
            target = raw_line[4:].strip()
            if target == "/dev/null":
                current_file = None
            elif target.startswith("b/"):
                current_file = target[2:]
            else:
                current_file = target
            continue
        if current_file is None:
            continue
        match = _HUNK.match(raw_line)
        if match:
            start = int(match.group(1))
            count = int(match.group(2)) if match.group(2) is not None else 1
            if count > 0:
                changed.setdefault(current_file, set()).update(range(start, start + count))

    return changed


def collect_git_diff(base_sha: str, repo_root: Path) -> dict[str, set[int]]:
    """Run ``git diff -U0 <base_sha>...HEAD`` and return added/modified lines per file."""
    proc = subprocess.run(
        ["git", "diff", "-U0", f"{base_sha}...HEAD"],
        cwd=repo_root,
        check=True,
        capture_output=True,
        text=True,
    )
    return parse_git_diff_added_lines(proc.stdout)


def compute_diff_coverage(overall: OverallCoverage, changed_lines: Mapping[str, set[int]]) -> DiffCoverage:
    """Intersect changed lines from git diff with JaCoCo measured lines."""
    per_file: list[FileDiffCoverage] = []
    total_covered = 0
    total_uncovered = 0

    for path in sorted(changed_lines):
        fc = overall.files.get(path)
        if fc is None:
            continue
        lines = changed_lines[path]
        cov = tuple(sorted(lines & fc.covered_lines))
        uncov = tuple(sorted(lines & fc.missed_lines))
        if cov or uncov:
            per_file.append(FileDiffCoverage(repo_path=path, covered_lines=cov, uncovered_lines=uncov))
            total_covered += len(cov)
            total_uncovered += len(uncov)

    return DiffCoverage(covered=total_covered, uncovered=total_uncovered, files=tuple(per_file))


def _format_changed_cell(diff: DiffCoverage) -> str:
    if diff.total == 0:
        return "none measured: the change touches no measured production Java line"
    return (
        f"**{diff.percent:.1f}%** ({diff.covered:,} of {diff.total:,} "
        f"measured changed lines; {diff.uncovered:,} uncovered)"
    )


def render_pr_block(overall: OverallCoverage, diff: DiffCoverage, run_url: str) -> str:
    """Render the PR description Markdown block between marker comments."""
    heading = f"### Test coverage, from [CI run]({run_url})" if run_url else "### Test coverage"
    return "\n".join([
        BEGIN,
        heading,
        "",
        "| | |",
        "|---|---|",
        f"| Changed lines covered | {_format_changed_cell(diff)} |",
        f"| Overall `simpleJconfig` | **{overall.line_percent:.1f}%** "
        f"({overall.covered_lines:,} of {overall.total_lines:,} lines; "
        f"branches {overall.branch_percent:.1f}%) |",
        END,
    ])


def render_step_summary(overall: OverallCoverage, diff: DiffCoverage | None) -> str:
    """Render a detailed Markdown report for ``$GITHUB_STEP_SUMMARY``."""
    lines = [
        "## simpleJconfig Test Coverage",
        "",
        f"- **Overall line coverage:** **{overall.line_percent:.1f}%** "
        f"({overall.covered_lines:,} / {overall.total_lines:,} lines)",
        f"- **Overall branch coverage:** **{overall.branch_percent:.1f}%** "
        f"({overall.covered_branches:,} / {overall.total_branches:,} branches)",
    ]
    if diff is not None:
        lines.append(f"- **PR changed lines covered:** {_format_changed_cell(diff)}")
    lines.extend(["", "### Per-file coverage", "", "| File | Lines | Line % | Branches |", "|---|---:|---:|---:|"])
    for path in sorted(overall.files):
        fc = overall.files[path]
        total = len(fc.covered_lines) + len(fc.missed_lines)
        pct = 100.0 if total == 0 else 100.0 * len(fc.covered_lines) / total
        btotal = fc.covered_branches + fc.missed_branches
        bpct = "—" if btotal == 0 else f"{100.0 * fc.covered_branches / btotal:.1f}%"
        lines.append(f"| `{path}` | {len(fc.covered_lines)}/{total} | {pct:.1f}% | {bpct} |")

    if diff is not None and diff.files:
        lines.extend(["", "### Changed lines in this PR", "", "| File | Changed covered | Uncovered lines |", "|---|---:|---|"])
        for fdc in diff.files:
            uncov_str = _compact_ranges(fdc.uncovered_lines) if fdc.uncovered_lines else "none"
            lines.append(f"| `{fdc.repo_path}` | {len(fdc.covered_lines)}/{fdc.total_measured} | {uncov_str} |")

    return "\n".join(lines) + "\n"


def _compact_ranges(nums: tuple[int, ...]) -> str:
    if not nums:
        return ""
    ranges: list[str] = []
    start = prev = nums[0]
    for n in nums[1:]:
        if n == prev + 1:
            prev = n
        else:
            ranges.append(f"{start}" if start == prev else f"{start}-{prev}")
            start = prev = n
    ranges.append(f"{start}" if start == prev else f"{start}-{prev}")
    return ", ".join(ranges)


def emit_github_annotations(diff: DiffCoverage, max_annotations: int = 25) -> None:
    """Emit advisory GitHub Actions warning annotations on uncovered changed lines."""
    emitted = 0
    for fdc in diff.files:
        for line_no in fdc.uncovered_lines:
            if emitted >= max_annotations:
                return
            print(f"::warning file={fdc.repo_path},line={line_no},title=Uncovered changed line::Changed line {line_no} is not covered by unit tests.")
            emitted += 1


def upsert_block(body: str | None, block: str) -> str:
    """Replace an existing marker-delimited block or append it to the PR description."""
    text = body or ""
    found = _BLOCK.search(text)
    if found:
        return text[:found.start()] + block + text[found.end():]
    return block if not text.strip() else text.rstrip("\n") + "\n\n" + block


def badge_color(percent: float) -> str:
    if percent >= 90.0:
        return "#4c1"       # brightgreen
    if percent >= 80.0:
        return "#97ca00"    # green
    if percent >= 70.0:
        return "#a4a61d"    # yellowgreen
    if percent >= 60.0:
        return "#dfb317"    # yellow
    if percent >= 50.0:
        return "#fe7d37"    # orange
    return "#e05d44"        # red


def render_badge_svg(percent: float, label: str = "coverage") -> str:
    """Render a crisp Shields-style flat SVG badge with zero external dependencies."""
    value = f"{percent:.1f}%"
    color = badge_color(percent)
    label_width = max(56, len(label) * 7 + 12)
    value_width = max(46, len(value) * 7 + 12)
    total_width = label_width + value_width
    label_x = label_width * 5
    value_x = (label_width + value_width / 2) * 10
    label_text_len = (label_width - 10) * 10
    value_text_len = (value_width - 10) * 10
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{total_width}" height="20" role="img" '
        f'aria-label="{label}: {value}">\n'
        f'  <title>{label}: {value}</title>\n'
        f'  <linearGradient id="s" x2="0" y2="100%">\n'
        f'    <stop offset="0" stop-color="#bbb" stop-opacity=".1"/>\n'
        f'    <stop offset="1" stop-opacity=".1"/>\n'
        f'  </linearGradient>\n'
        f'  <clipPath id="r">\n'
        f'    <rect width="{total_width}" height="20" rx="3" fill="#fff"/>\n'
        f'  </clipPath>\n'
        f'  <g clip-path="url(#r)">\n'
        f'    <rect width="{label_width}" height="20" fill="#555"/>\n'
        f'    <rect x="{label_width}" width="{value_width}" height="20" fill="{color}"/>\n'
        f'    <rect width="{total_width}" height="20" fill="url(#s)"/>\n'
        f'  </g>\n'
        f'  <g fill="#fff" text-anchor="middle" font-family="Verdana,Geneva,DejaVu Sans,sans-serif" '
        f'text-rendering="geometricPrecision" font-size="110">\n'
        f'    <text aria-hidden="true" x="{label_x}" y="150" fill="#010101" fill-opacity=".3" '
        f'transform="scale(.1)" textLength="{label_text_len}">{label}</text>\n'
        f'    <text x="{label_x}" y="140" transform="scale(.1)" fill="#fff" '
        f'textLength="{label_text_len}">{label}</text>\n'
        f'    <text aria-hidden="true" x="{int(value_x)}" y="150" fill="#010101" fill-opacity=".3" '
        f'transform="scale(.1)" textLength="{value_text_len}">{value}</text>\n'
        f'    <text x="{int(value_x)}" y="140" transform="scale(.1)" fill="#fff" '
        f'textLength="{value_text_len}">{value}</text>\n'
        f'  </g>\n'
        f'</svg>\n'
    )


def _github_request(method: str, url: str, token: str, payload: Mapping[str, Any] | None = None) -> dict[str, Any]:
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        method=method,
        headers={
            "Authorization": f"Bearer {token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": _API_VERSION,
            "Content-Type": "application/json",
        },
    )
    with urllib.request.urlopen(req) as resp:  # noqa: S310
        return json.load(resp)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="simpleJconfig JaCoCo coverage reporter and badge generator")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_sum = sub.add_parser("summary", help="Print Markdown coverage summary and optional PR diff annotations")
    p_sum.add_argument("--jacoco-xml", type=Path, required=True)
    p_sum.add_argument("--repo-root", type=Path, default=Path("."))
    p_sum.add_argument("--base-sha", default="")
    p_sum.add_argument("--summary-file", type=Path, default=None)
    p_sum.add_argument("--annotate", action="store_true")

    p_pr = sub.add_parser("pr-description", help="Publish overall + changed-line coverage into PR description")
    p_pr.add_argument("--jacoco-xml", type=Path, required=True)
    p_pr.add_argument("--repo-root", type=Path, default=Path("."))
    p_pr.add_argument("--base-sha", required=True)

    p_badge = sub.add_parser("badge", help="Generate SVG coverage badge from JaCoCo XML")
    p_badge.add_argument("--jacoco-xml", type=Path, required=True)
    p_badge.add_argument("--repo-root", type=Path, default=Path("."))
    p_badge.add_argument("--output", type=Path, required=True)

    args = parser.parse_args(argv)
    overall = parse_jacoco_xml(args.jacoco_xml, args.repo_root.resolve())

    if args.cmd == "badge":
        svg = render_badge_svg(overall.line_percent)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(svg, encoding="utf-8")
        print(f"Generated coverage badge ({overall.line_percent:.1f}%) at {args.output}")
        return 0

    if args.cmd == "summary":
        diff = None
        if args.base_sha:
            changed = collect_git_diff(args.base_sha, args.repo_root.resolve())
            diff = compute_diff_coverage(overall, changed)
            if args.annotate:
                emit_github_annotations(diff)
        md = render_step_summary(overall, diff)
        if args.summary_file is not None:
            with args.summary_file.open("a", encoding="utf-8") as fh:
                fh.write(md)
        else:
            print(md, end="")
        return 0

    if args.cmd == "pr-description":
        changed = collect_git_diff(args.base_sha, args.repo_root.resolve())
        diff = compute_diff_coverage(overall, changed)
        repository = os.environ["GITHUB_REPOSITORY"]
        pr_number = os.environ["PR_NUMBER"]
        token = os.environ["GITHUB_TOKEN"]
        run_url = os.environ.get("RUN_URL", "")
        block = render_pr_block(overall, diff, run_url)
        url = f"https://api.github.com/repos/{repository}/pulls/{pr_number}"
        current = _github_request("GET", url, token).get("body")
        updated = upsert_block(current, block)
        if updated == current:
            print("PR description already carries current coverage numbers.")
            return 0
        _github_request("PATCH", url, token, {"body": updated})
        print(
            f"Published coverage to PR #{pr_number}: "
            f"changed={diff.covered}/{diff.total} ({diff.percent:.1f}%), "
            f"overall={overall.line_percent:.1f}%"
        )
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())
