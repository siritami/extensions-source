"""Writes a Markdown report of one module's lint findings.

Usage: lint-report.py <module-dir> <output.md>  (run from the repository root, after lintRelease)

The file is only written when the module has findings, so a caller can test for its existence.
"""

import json
import os
import sys
from pathlib import Path
from urllib.parse import unquote, urlparse


def rule_text(rule: dict) -> str:
    """The rule's explanation, as the one-line "why this needs fixing"."""
    help_ = rule.get("help") or {}
    text = help_.get("markdown") or help_.get("text")
    if not text:
        text = (rule.get("fullDescription") or {}).get("text", "")
    return " ".join(text.split())


def relative_to_root(path: Path, root: Path) -> str:
    """The repository-relative path of [path], whether or not the SARIF URI was absolute."""
    for candidate in (path, Path(str(path).lstrip("/"))):
        try:
            return candidate.resolve().relative_to(root).as_posix()
        except (ValueError, OSError):
            continue
    return path.as_posix().lstrip("/")


def main() -> None:
    module_dir = Path(sys.argv[1])
    output = Path(sys.argv[2])
    root = Path.cwd().resolve()

    findings = []
    for report in sorted(module_dir.glob("build/reports/lint-results-*.sarif")):
        for run in json.loads(report.read_text()).get("runs", []):
            rules = {rule.get("id"): rule for rule in run.get("tool", {}).get("driver", {}).get("rules", [])}
            bases = {key: value["uri"] for key, value in run.get("originalUriBaseIds", {}).items()}
            for result in run.get("results", []):
                location = result["locations"][0]["physicalLocation"]
                artifact = location["artifactLocation"]
                uri = bases.get(artifact.get("uriBaseId"), "") + artifact["uri"]
                path = Path(unquote(urlparse(uri).path))
                file = relative_to_root(path, root)
                line = location.get("region", {}).get("startLine", 1)
                rule_id = result.get("ruleId", "")
                findings.append((
                    result.get("level", "warning"),
                    rule_id,
                    file,
                    line,
                    " ".join(result.get("message", {}).get("text", "").split()),
                    rule_text(rules.get(rule_id, {})),
                ))

    if not findings:
        print(f"No lint findings in {module_dir}")
        return

    findings.sort(key=lambda finding: (finding[2], finding[3], finding[1]))

    lines = [
        f"# Lint report: `{module_dir.as_posix()}`",
        "",
        f"{len(findings)} finding(s).",
        "",
        "| Severity | Rule | Location | Message | Why |",
        "|---|---|---|---|---|",
    ]
    for level, rule, file, line, message, why in findings:
        cells = (level, f"`{rule}`", f"`{file}:{line}`", message, why)
        lines.append("| " + " | ".join(cell.replace("|", "\\|") for cell in cells) + " |")

    output.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote {len(findings)} finding(s) to {output}")

    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
