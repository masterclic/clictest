# Publishing to GitHub Marketplace (for the owner of masterclic/clictest)

Listing: `https://github.com/marketplace/actions/clictest-execution`. The page shows `README.md`, and the name, description and icon from `action.yml`.
GitHub does not review actions; the listing is live as soon as the release is published.

## Before each release

1. The code is on the `master` branch of `masterclic/clictest`.
2. `java ClicTest.java --self-test` prints `self-test OK`.
3. `ClicTestCICIDServices.war` is deployed on the client's ClicTest server. CI plans need it; the older way uses ClicTestJenkinsService.
4. A test repository has run a real plan with `uses: masterclic/clictest@master`: one that passes and one that fails.

## First time: publish the listing

Sign in to GitHub as **masterclic**, with two-factor authentication turned on.

1. Open `https://github.com/masterclic/clictest/blob/master/action.yml` and click **Draft a release** in the banner.
2. Tick **Publish this Action to the GitHub Marketplace**. If the box is disabled, open the link next to it, read the GitHub Marketplace Developer Agreement and accept it.
3. Wait for **Everything looks good!**.
4. Primary category: **Testing**. Second category: **Continuous integration**.
5. Tag: `v1.3.0`, created on publish. Target: `master`.
6. Title: `v1.3.0: run ClicTest CI plans`. Describe what changed.
7. Click **Publish release**.

Then move `v1`, because the documents tell clients to use `@v1`. This changes what every workflow using `@v1` runs from then on:

```bash
git fetch masterclic --tags --force
git tag -f v1 v1.3.0
git push -f masterclic v1
```

Check that the Marketplace page opens, and run the README's quick start in a test repository.

## Later releases

Repeat the checks, then **Releases > Draft a new release** with the next tag, keep the Marketplace box ticked, publish, and move `v1` to the new tag.
A change that breaks existing workflows needs `v2.0.0` and a new `v2` tag; leave `v1` where it is.

## Going back

Move `v1` to the previous version, for example `git tag -f v1 v1.2.0`, then `git push -f masterclic v1`.
`v1.2.0` and older cannot run CI plans.

## Things to keep

- `name` in `action.yml`: it is the listing's identity and address.
- One `action.yml`, at the root, in a public repository.
