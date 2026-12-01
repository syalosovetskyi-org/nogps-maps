#!/usr/bin/env python3
"""Checks the JUnit reports of the Android unit tests of NonGPS Maps (serg/tasks: CI of the fork).

Usage: nogps_junit_check.py <module_dir> <results_subdir> [<module_dir> <results_subdir> ...]
  e.g. android/sdk testDebugUnitTest android/app testWebDebugUnitTest

Fails (exit 1) when:
  * a results directory has no reports at all (the task did not run its tests);
  * a test class from src/test has no report (the class was silently not run);
  * any test failed or errored.
Skipped tests are listed in the summary, they do not fail the check.
Writes a Markdown table to $GITHUB_STEP_SUMMARY when it is set.
"""
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def test_classes(module: Path) -> set[str]:
    """Fully qualified names of the test classes in src/test (one class per file, named after the file)."""
    names = set()
    for src in (module / "src" / "test").rglob("*"):
        if src.suffix not in (".java", ".kt") or not src.stem.endswith("Test"):
            continue
        match = re.search(r"^\s*package\s+([\w.]+)", src.read_text(encoding="utf-8"), re.M)
        package = match.group(1) + "." if match else ""
        names.add(package + src.stem)
    return names


def main(argv: list[str]) -> int:
    if len(argv) < 2 or len(argv) % 2:
        print("usage: nogps_junit_check.py <module_dir> <results_subdir> ...", file=sys.stderr)
        return 2
    problems = []
    rows = []
    total = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
    for module_dir, subdir in zip(argv[::2], argv[1::2]):
        module = Path(module_dir)
        results = module / "build" / "test-results" / subdir
        reports = sorted(results.glob("TEST-*.xml"))
        if not reports:
            problems.append(f"{results}: no JUnit reports, the tests of {module_dir} did not run")
            continue
        counts = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
        reported = set()
        for report in reports:
            suite = ET.parse(report).getroot()
            reported.add(suite.get("name"))
            for key in counts:
                counts[key] += int(suite.get(key, "0"))
            for case in suite.iter("testcase"):
                if case.find("failure") is not None or case.find("error") is not None:
                    problems.append(f"{subdir}: FAILED {case.get('classname')}.{case.get('name')}")
        missing = sorted(test_classes(module) - reported)
        for name in missing:
            problems.append(f"{subdir}: no report for {name}, the class was not run")
        rows.append((f"{module_dir} {subdir}", len(reports), counts))
        for key in total:
            total[key] += counts[key]

    lines = ["| Task | Classes | Tests | Failed | Errors | Skipped |", "|---|---|---|---|---|---|"]
    for name, classes, c in rows:
        lines.append(f"| {name} | {classes} | {c['tests']} | {c['failures']} | {c['errors']} | {c['skipped']} |")
    lines.append(f"| **total** | | **{total['tests']}** | {total['failures']} | {total['errors']} | {total['skipped']} |")
    table = "\n".join(lines)
    print(table)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("### Android unit tests\n\n" + table + "\n")
            if problems:
                out.write("\n**Problems:**\n\n" + "\n".join(f"- {p}" for p in problems) + "\n")

    if total["tests"] == 0 and not problems:
        problems.append("zero tests ran")
    for problem in problems:
        print(f"::error::{problem}")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
