# ClicTest Execution

Run your [ClicTest](https://preprod.clictest.com) browser tests from GitHub Actions. The action starts a ClicTest **CI plan**, waits for it,
and shows the result and the report links in the job.

- **Testers stay in ClicTest.** The plan holds the test suites, versions and browsers. Changing it does not change the workflow file.
- **One secret.** An API key that works for one project and expires. No ClicTest password in GitHub.
- **Clear results.** The job fails when a test fails. The run's summary lists every test suite and browser, with HTML and PDF reports.
- **Clean stop.** Cancelling the job stops the tests in ClicTest too.

## Quick start

You need a ClicTest account, a published CI plan and its Plan ID.

1. In ClicTest, open your user menu > **API Keys** and create a key for the plan's project.
2. In your GitHub repository, open **Settings > Secrets and variables > Actions** and save the key as `CLICTEST_API_KEY`.
3. Add `.github/workflows/clictest.yml`, with your own Plan ID:

```yaml
name: ClicTest

on:
  push:
    branches: [main]
  pull_request:
  workflow_dispatch:

jobs:
  clictest:
    runs-on: ubuntu-latest
    steps:
      - id: clictest
        uses: masterclic/clictest@v1
        with:
          api-key: ${{ secrets.CLICTEST_API_KEY }}
          plan-id: 101
```

4. Open **Actions > ClicTest > Run workflow**.

The [setup guide](https://github.com/masterclic/clictest/blob/master/docs/client-setup.md) has all prerequisites, each step in detail, nightly runs, several plans, your own runners and troubleshooting.

## Inputs

| Input | Required | Default | Meaning |
|---|---|---|---|
| `plan-id` | yes | | The Plan ID shown in ClicTest |
| `api-key` | yes | | ClicTest API key of the plan's project. Always from a secret |
| `on-failure` | no | the plan's setting | `fail`, or `warn` to report failures and keep the job green |
| `timeout-minutes` | no | `330` | Minutes to wait for the whole plan; then it is stopped |
| `poll-interval-seconds` | no | `10` | Seconds between status checks |
| `service-url` | no | the ClicTest service | Only when ClicTest support gives you another address |
| `java-version` | no | `17` | JDK the action installs for itself. `''` uses the Java already on the runner |

## Outputs

| Output | Meaning |
|---|---|
| `result` | `success` or `failure` |
| `run-id` | Number of the plan run in ClicTest |
| `html-report-url` | Report of the first failed test suite and browser, or of the first one when all passed |
| `pdf-report-url` | The same report as PDF |

## Good to know

- The published revision of the plan runs. Drafts do not.
- Web browsers only. Test suites with parameterized test cases are not supported yet.
- The runner needs outgoing HTTPS access to `preprod.clictest.com`, port 8443.
- Pull requests from forks and from Dependabot do not get the API key, so ClicTest does not run for them.
- `@v1` gets fixes automatically. Use a full version such as `@v1.3.0` to stay on one release.

Workflows that pass `test-suites`, `username` and `password` keep working: see [the older way](https://github.com/masterclic/clictest/blob/master/docs/without-a-plan.md).
