# Run ClicTest from GitHub Actions: client setup guide

After this setup, GitHub starts your ClicTest tests on every push, pull request or click, waits for them, and shows the
result and report links in the job. The tests run on ClicTest's machines or on your own computer, not on GitHub's.

The action is **ClicTest Execution** in GitHub Marketplace:
<https://github.com/marketplace/actions/clictest-execution>. There is nothing to install or buy in GitHub; a small file in your repository uses it.

Two people are usually involved:

- **Tester**, who works in ClicTest and decides what runs.
- **Repository admin**, who does the setup in GitHub once, in about ten minutes.

## 1. Prerequisites

In ClicTest (tester):

- [ ] A ClicTest user with permission to execute web automation test suites in the project.
- [ ] A **published CI plan** in that project, and its **Plan ID** (for example `101`). See step 1 below.
- [ ] The plan passes with **Run now** in ClicTest. Do this before touching GitHub: it separates test problems from setup problems.
- [ ] If the plan uses local browsers: that computer is switched on, with the ClicTest client agent running, whenever GitHub runs the plan.

In GitHub (repository admin):

- [ ] Admin access to the repository, to add a secret.
- [ ] Actions allowed under **Settings > Actions > General**. If your organization limits actions, add `masterclic/clictest@*` to the allowed list and allow actions created by GitHub.
      "Allow actions by Marketplace verified creators" alone is not enough.
- [ ] A runner that can reach your ClicTest's `service-url` (see step 4). GitHub's own runners (`ubuntu-latest`) can when that address is open to the internet.
      If your ClicTest is only on your internal network, use your own runner there. A firewall must allow the runner to reach the port in the address, usually **8443**.

You do not need to install anything, check out code, or put a ClicTest user name or password in GitHub.

## 2. Setup

### Step 1: Make and test the plan (tester)

1. In ClicTest, open **Parallel Execution**, tick the test suites, create their configurations, and click **Save as CI Plan**.
   You can also use **CI/CD Plans > + New CI Plan**.
2. Under **CI/CD Plans**, click **Run now** on the plan and wait for **Passed**.
3. Note the **Plan ID**.

### Step 2: Create an API key (tester or admin)

1. In ClicTest, open your user menu > **API Keys** > **+ Create API Key**.
2. Give it a name such as `GitHub, web shop`, choose the plan's project, and choose when it expires (90 days is suggested).
3. Copy the key. It is shown only once.

The key works for that one project only, and can do nothing but run CI plans. Put it straight into GitHub (step 3); do not send it by chat or e-mail.
If the admin is another person, they can create the key with their own ClicTest user, provided it has the permission from section 1.

### Step 3: Save the key as a secret (admin)

1. In GitHub, open the repository > **Settings > Secrets and variables > Actions > New repository secret**.
2. Name: `CLICTEST_API_KEY`. Secret: the key. Click **Add secret**.

### Step 4: Add the action from GitHub Marketplace (admin)

1. In the repository, choose **Add file > Create new file** and name it `.github/workflows/clictest.yml`.
2. Paste the content below. In ClicTest, the plan's **GitHub Setup** tab has this file ready to copy or download,
   with your Plan ID and your ClicTest's own `service-url` already filled in.

If you already have a workflow, add only the ClicTest step to it. You can find the action from GitHub too: search for **ClicTest Execution** in
Marketplace, or in the panel beside the workflow editor.

The Marketplace page's **Use latest version** button gives a full version, such as `masterclic/clictest@v1.3.0`. That works, but stays on that release.
With `masterclic/clictest@v1`, as below, you get fixes without changing the file.

```yaml
# ClicTest CI plan 101: My plan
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
          service-url: https://clictest.example.com:8443/ClicTestCICIDServices/rest
          api-key: ${{ secrets.CLICTEST_API_KEY }}
          plan-id: 101
```

The `service-url` and Plan ID above are examples; use the ones from your **GitHub Setup** tab. Every ClicTest installation has its own address.
Change `main` if your main branch has another name (`master` in some repositories).
Commit the file to the main branch. The **Run workflow** button only appears once the file is there.

### Step 5: Check it (admin)

1. Open the repository's **Actions** tab > **ClicTest** > **Run workflow**.
2. Open the run. The job log shows each test suite and browser as it runs; the **Summary** page shows the results with HTML and PDF report links.
3. In ClicTest, the same run is under the plan's **Run History**.

## 3. Daily use

| You want to | Do this | GitHub file changes? |
|---|---|---|
| Add or remove test suites, versions or browsers | Edit the plan in ClicTest and click **Publish** | No |
| Try changes without affecting GitHub | **Save Draft**. GitHub keeps running the published revision | No |
| Go back to earlier settings | Plan > **Change History > Restore** | No |
| Start the tests by hand | GitHub: **Actions > ClicTest > Run workflow**. ClicTest: **Run now** | No |
| See why a run failed | GitHub: the run's **Summary**. ClicTest: **Run History > Reports** | No |
| Run another plan | Add its Plan ID to the file (see below) | Yes |

**When does the job fail?** When a test case fails or does not run, or when a browser is missing or offline.
To report failures but keep the job green, choose "Show a warning, the CI build passes" in the plan's Settings, or add `on-failure: warn` to the file.

**Before the key expires**, create a new one, replace the value of `CLICTEST_API_KEY`, run the workflow once, then revoke the old key.
GitHub does not remind you; put the date in your calendar.

## 4. Common changes to the file

### Run every night

Add under `on:`. The time is UTC, and GitHub uses the file on the main branch.

```yaml
  schedule:
    - cron: '0 1 * * *'
```

### Keep the address in one place

With many repositories, you can store the address as a variable instead of writing it in each file. It is not a secret.

1. In GitHub, open **Settings > Secrets and variables > Actions > Variables** (of the repository or the organization).
2. Add the variable `CLICTEST_SERVICE_URL` with the `service-url` from ClicTest.
3. In the file, write `service-url: ${{ vars.CLICTEST_SERVICE_URL }}`.

### Run after your deployment

Put the ClicTest job in the workflow that deploys, so that the tests see the new version:

```yaml
jobs:
  deploy:
    runs-on: ubuntu-latest
    steps:
      - run: echo "your deployment steps"

  clictest:
    needs: deploy
    runs-on: ubuntu-latest
    steps:
      - uses: masterclic/clictest@v1
        with:
          service-url: https://clictest.example.com:8443/ClicTestCICIDServices/rest
          api-key: ${{ secrets.CLICTEST_API_KEY }}
          plan-id: 101
```

### Run several plans

One API key covers all plans of its project.

```yaml
jobs:
  clictest:
    runs-on: ubuntu-latest
    strategy:
      fail-fast: false
      matrix:
        plan: [101, 102]
    steps:
      - uses: masterclic/clictest@v1
        with:
          service-url: https://clictest.example.com:8443/ClicTestCICIDServices/rest
          api-key: ${{ secrets.CLICTEST_API_KEY }}
          plan-id: ${{ matrix.plan }}
```

### Block a merge when tests fail

Run the workflow once on a pull request. Then, under **Settings > Branches** (or **Rules**), protect the main branch and require the status check **clictest**.

### Use the result in later steps

```yaml
      - if: always()
        run: echo "Report ${{ steps.clictest.outputs.html-report-url }}"
```

The step above it needs `id: clictest`. Outputs: `result`, `run-id`, `html-report-url`, `pdf-report-url`.

### Use your own runner

```yaml
    runs-on: [self-hosted, Windows]
```

The runner downloads Java by itself. Without internet access for that, install JDK 17 or newer on it and add `java-version: ''` under `with:`.
Do not use your own runner for a public repository: a stranger's pull request could run code on it.

### Options

| Option | Default | Meaning |
|---|---|---|
| `plan-id` | | Required. The Plan ID from ClicTest |
| `service-url` | | Required. Your ClicTest's address, from the **GitHub Setup** tab |
| `api-key` | | Required. Always from a secret |
| `on-failure` | the plan's setting | `fail` or `warn` |
| `timeout-minutes` | `330` | How long to wait for the whole plan; then it is stopped. GitHub's own runners stop a job after 6 hours |
| `java-version` | `17` | `''` uses the Java already on the runner |

## 5. Troubleshooting

| Message or symptom | What to do |
|---|---|
| `service-url is missing or is not a web address` | Copy `service-url` from the plan's **GitHub Setup** tab. If the file uses `vars.CLICTEST_SERVICE_URL`, check that this variable exists for the repository |
| `api-key is missing` | The secret `CLICTEST_API_KEY` is not in this repository, or its name differs. Pull requests from forks and from Dependabot do not get this secret, by GitHub's design |
| `The ClicTest API key is missing, wrong, expired or revoked` | Create a new key and replace the secret's value |
| `CI plan 101 was not found in this API key's project` | Wrong Plan ID, the plan was deleted, or the key was created for another project |
| `CI plan 101 is not published yet` | Open the plan in ClicTest and click **Publish** |
| `ClicTest could not be used at ...` | The runner cannot reach your `service-url`, or the address is wrong. Compare it with the **GitHub Setup** tab, allow the port in your firewall, or ask ClicTest support whether the service is up |
| `The ClicTest client agent on ... is not connected` | Switch that computer on and start the ClicTest client agent |
| `... is not installed on ...` or `... is not set up on ...` | The browser was updated or removed. In the plan, open the test suite's configuration, pick the browser again, and tick "Always use the version that is installed" |
| `has parameterized test cases, which CI plans can not run yet` | Remove that test suite from the plan |
| `Unexpected input(s) 'plan-id', 'api-key'` | The file uses a version older than `v1.3.0`. Use `masterclic/clictest@v1` |
| No **Run workflow** button | The file is not on the main branch, or not in `.github/workflows/` |
| Nothing runs on push | The branch name under `branches:` differs from your branch |
| The action is not allowed to be used | Add `masterclic/clictest@*` to the allowed list under **Settings > Actions > General** |

When you contact support, send the link to the GitHub run, the Plan ID and the run number. Never send the API key.
