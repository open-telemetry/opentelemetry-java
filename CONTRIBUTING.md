# Contributing

Welcome to the OpenTelemetry Java repository!

Before you start, see the OpenTelemetry general
[contributing](https://github.com/open-telemetry/community/blob/main/guides/contributor/README.md)
requirements and recommendations.

## CLA and license

Review the project [license](LICENSE) and sign the
[CNCF CLA](https://identity.linuxfoundation.org/projects/cncf). A signed CLA will be enforced by an
automatic check once you submit a PR, but you can also sign it after opening your PR.

## Build and coding patterns

See [docs/knowledge/README.md](docs/knowledge/README.md) for coding patterns, build conventions,
testing guidance, and API stability rules. Build requirements and common commands are in
[docs/knowledge/build.md](docs/knowledge/build.md).

## PR review

After you submit a PR, it will be reviewed by the project maintainers and approvers. Not all
maintainers need to review a particular PR, but merging to the base branch is authorized to
restricted members (administrators).

Contributors without an official project role are encouraged to review PRs. This is a useful signal
for maintainers and is a requirement if you are interested in joining the project in an official
capacity.

This repository sits at the base of a large ecosystem: widely deployed, a target for attackers, and
sensitive to performance regressions. Expect a high level of scrutiny on API surface, security,
performance, and maintainability, including on small changes. This reflects the project's position,
not distrust of contributors. Back-and-forth during review is normal.

### Review priorities

Review capacity is limited. AI-assisted development makes producing changes easier, but
understanding, validating, and taking responsibility for them still require substantial human
attention. We cannot promise to review every PR promptly, or at all. Reviews are not first-come,
first-served.

We have [project priorities](https://github.com/open-telemetry/opentelemetry-java/issues/TODO) we
want to advance, and give more review attention to contributions and reviews that help move them
forward.

For proposals beyond those priorities, experience using the library is a valuable signal. It gives
us more confidence that the problem is real and the proposed change will help. Speculative
improvements without convincing evidence of a problem receive less priority. Producing a PR is not,
by itself, evidence that the project benefits from maintaining it.

We also give more review attention to contributors who help sustain the project through thoughtful
reviews, well-scoped changes, build and test maintenance, and documentation improvements. Prior
collaboration is a factor, not a prerequisite.

### Human understanding and responsibility

We expect PRs and reviews that a person understands and takes responsibility for. AI tools can help,
but we expect authors and reviewers to independently evaluate their output and be prepared to
explain it. We especially value reviews that consider a change's fit and tradeoffs beyond checking
it against documented rules.

### Keeping active reviews moving

Reviewing every open PR in rotation would spread attention too thin and repeatedly require reviewers
to rebuild context. We instead focus on a smaller set of PRs and aim to move each toward a
conclusion quickly. Authors may wait for an initial review, but once it starts, our aim is a
responsive conversation rather than another long wait between replies. Timely responses from both
authors and reviewers help make this work, though we do not expect continuous availability.

Growing the pool of active reviewers, approvers, and maintainers will help us give more PRs this
focused attention.

### Open PR limit

To keep the review backlog more manageable,
[GitHub configuration](.github/repository-settings.md#moderation--interaction-limits--pull-request-limits)
limits each contributor to 3 open PRs, including drafts.

### Draft PRs

Draft PRs are welcome, especially when exploring new ideas or experimenting with a hypothesis.
However, draft PRs may not receive the same degree of attention, feedback, or scrutiny unless
requested directly. In order to help keep the PR backlog maintainable, drafts older than 6 months
will be closed by the project maintainers. This should not be interpreted as a rejection. Closed PRs
may be reopened by the author when time or interest allows.

### Test coverage

CI reports a code coverage delta on every PR. The threshold is a signal for reviewer attention, not
a merge gate. Above it, coverage is not something reviewers will dwell on. Below it, reviewers will
look more closely at what is uncovered, and the outcome may be adding tests, agreeing that more
coverage is impractical, or restructuring the code for testability. A red coverage check alone does
not block a PR.

### Build failures

Transient CI failures happen on a build matrix of a size this project uses. A red check does not, by
itself, affect how your PR is reviewed.

* Failing across all Java versions and operating systems: likely a real issue in the change, worth
  fixing before requesting review.
* Only one or a handful of jobs failing: probably transient. Most required jobs cannot be re-run by
  contributors, so a maintainer will re-run them, and these failures are not held against the
  contribution.
* If re-runs are slow, a friendly ping on the PR is welcome.

## Project scope

`opentelemetry-java` contains the core components upon which instrumentation and extensions are
built. Its scope is limited to components which implement concepts defined in the
[OpenTelemetry Specification](https://github.com/open-telemetry/opentelemetry-specification). New
features or behavior changes should follow the specification — if the specification doesn't cover
your change, file an issue or submit a PR there first. Exceptions to strict spec alignment include:

* The [API incubator](./api/incubator) and [SDK incubator](./sdk-extensions/incubator) contain
  prototypes discussed in the specification or
  [OTEPs](https://github.com/open-telemetry/opentelemetry-specification/tree/main/oteps) with a
  reasonable chance of becoming part of the specification, subject to maintainers' discretion.
* Components like the [Kotlin Extension](./extensions/kotlin) are included when required for the API
  / SDK to function in key areas of the Java ecosystem, subject to maintainers' discretion.
* As a general rule, components which implement semantic conventions belong elsewhere.

For an overview of the other repositories in the OpenTelemetry Java ecosystem, see
[opentelemetry.io/docs/languages/java/intro/#repositories](https://opentelemetry.io/docs/languages/java/intro/#repositories).

## Benchmarks

JMH benchmark instructions live in
[docs/knowledge/other-tasks.md#benchmarks-jmh](docs/knowledge/other-tasks.md#benchmarks-jmh). If you
are submitting a performance-sensitive PR, include JMH output (number of threads, iterations, scores
with error margins) so reviewers can evaluate the change.

## User-facing documentation

End-user documentation for the Java SDK lives at
[opentelemetry.io/docs/languages/java/](https://opentelemetry.io/docs/languages/java/), with source
in [github.com/open-telemetry/opentelemetry.io](https://github.com/open-telemetry/opentelemetry.io).
If your change affects user-visible behavior — configuration options, new features, changed defaults
— please update or open an issue against the documentation there.
