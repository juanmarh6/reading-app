# Skill Registry — reading-app

<!-- Auto-generated index. SKILL.md remains the source of truth; pass exact paths to agents. -->

Last updated: 2026-09-27

## Sources scanned

- `/home/juanma/.config/opencode/skills`
- Project skill directories: none found

## Skills

| Skill | Trigger / description | Scope | Path |
| --- | --- | --- | --- |
| `chained-pr` | Trigger: PRs over 400 lines, stacked PRs, review slices. Split oversized changes into chained PRs that protect review focus. | user | `/home/juanma/.config/opencode/skills/chained-pr/SKILL.md` |
| `cognitive-doc-design` | Design docs that reduce cognitive load. Trigger: writing guides, READMEs, RFCs, onboarding, architecture, or review-facing docs. | user | `/home/juanma/.config/opencode/skills/cognitive-doc-design/SKILL.md` |
| `go-testing` | Trigger: Go tests, go test coverage, Bubbletea teatest, golden files. Apply focused Go testing patterns. | user | `/home/juanma/.config/opencode/skills/go-testing/SKILL.md` |
| `judgment-day` | Trigger: judgment day, dual review, adversarial review, juzgar. Run explicit blind dual review with at most two scoped fix/re-judgment rounds. | user | `/home/juanma/.config/opencode/skills/judgment-day/SKILL.md` |
| `skill-creator` | Trigger: new skills, agent instructions, documenting AI usage patterns. Create LLM-first skills with valid frontmatter. | user | `/home/juanma/.config/opencode/skills/skill-creator/SKILL.md` |
| `skill-improver` | Trigger: improve skills, audit skills, refactor skills, skill quality. Audit and upgrade existing LLM-first skills. | user | `/home/juanma/.config/opencode/skills/skill-improver/SKILL.md` |
| `work-unit-commits` | Plan commits as reviewable work units. Trigger: implementation, commit splitting, chained PRs, or keeping tests and docs with code. | user | `/home/juanma/.config/opencode/skills/work-unit-commits/SKILL.md` |

## Loading protocol

1. Match task context and target files against the trigger descriptions.
2. Pass matching exact `SKILL.md` paths to the agent before work.
3. Read the full skill source of truth; this registry is an index, not a summary.
4. SDD skills and shared SDD resources are excluded from this general registry.
