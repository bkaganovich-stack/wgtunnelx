# WG Tunnel X releases: setup and maintenance

**English** · [Русский](RELEASING.ru.md)

## One-time setup (≈15 minutes)

### 1. Repository

Create a **regular** public repository named `wgtunnelx` (the *New repository* button, no README or license). Don't use the *Fork* button: scheduled GitHub Actions workflows are disabled by default in forks of public repositories ([docs](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/disable-and-enable-workflows)), and all of the automation runs on a schedule.

```sh
git remote add origin https://github.com/<owner>/wgtunnelx.git
git push -u origin main
```

If the owner isn't `bkaganovich-stack`, change `updateRepository` in `wgtunnelx.properties`: that's where the app looks for updates.

### 2. Actions permissions

*Settings → Actions → General → Workflow permissions* → **Read and write permissions**. Without this, the workflows can't push merges and tags or create releases.

### 3. Signing key

Every release has to be signed with the same key, otherwise Android won't install an update over the existing app. Keep a copy of the key and its passwords outside GitHub.

```sh
keytool -genkeypair -v -keystore wgtunnelx.jks -alias wgtunnelx \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 wgtunnelx.jks > wgtunnelx.jks.b64     # macOS: base64 -i wgtunnelx.jks
```

*Settings → Secrets and variables → Actions → New repository secret*:

| Secret | Value |
| --- | --- |
| `KEYSTORE` | contents of `wgtunnelx.jks.b64` |
| `SIGNING_STORE_PASSWORD` | keystore password |
| `SIGNING_KEY_ALIAS` | `wgtunnelx` |
| `SIGNING_KEY_PASSWORD` | key password |

By default keytool creates a PKCS12 keystore, where the key password is the same as the keystore password, even if you typed a different one when creating it. The build checks the secrets before compiling (`scripts/verify-keystore.sh`) and tells you which one is wrong.

### 4. `SYNC_TOKEN` for merges (recommended)

**Why.** The `x-upstream-release` workflow pushes upstream commits to `main`. If even one of them touches files in `.github/workflows` (upstream edits its workflows regularly), GitHub rejects the push made with the built-in `GITHUB_TOKEN`: such commits need the `workflows` permission, and `GITHUB_TOKEN` can't be given it. The release then fails at the *Push main* step and the workflow opens an issue. `SYNC_TOKEN` covers this case. Until it's set, the workflow uses `GITHUB_TOKEN`, and everything works up to the first upstream release of that kind.

**Creating the token.**

1. Open <https://github.com/settings/personal-access-tokens/new> (*avatar → Settings → Developer settings → Personal access tokens → Fine-grained tokens → Generate new token*).
2. **Token name:** `wgtunnelx-sync`. **Description:** for example, "WG Tunnel upstream merges".
3. **Resource owner:** your account (`bkaganovich-stack`).
4. **Expiration:** the longest period available. Put the expiry date in your calendar: after it, merges go back to depending on `GITHUB_TOKEN` (see "Renewal" below).
5. **Repository access:** *Only select repositories* → `wgtunnelx`. The token doesn't need access to any other repository.
6. **Permissions → Repository permissions:**
   - **Contents:** *Read and write*;
   - **Workflows:** *Read and write*;
   - **Metadata:** *Read-only* (GitHub turns it on by itself).

   Leave everything else at *No access*.
7. Click **Generate token** and copy the value (`github_pat_…`) right away: GitHub shows it only once.

**The secret.** In the `wgtunnelx` repository: *Settings → Secrets and variables → Actions → Repository secrets → New repository secret*. **Name:** `SYNC_TOKEN`, **Secret:** the token you copied. If the secret already exists, click the pencil next to it and paste the new value.

**How to check it.** There's no separate check: the token is only used when merging upstream. The sign that it works is that the *Push main* step in `x-upstream-release` passes even for releases where upstream changed its workflows.

**Renewal.** GitHub emails you when the token is about to expire. Open it under *Fine-grained tokens* → **Regenerate token**, then update the `SYNC_TOKEN` secret with the new value. If the token has already expired, `x-upstream-release` fails at its very first step (*checkout*) once a new upstream release comes out, and GitHub emails you about the failed run. No issue is opened in that case, because the workflow never gets as far as the merge. After updating the secret, run `x-upstream-release` by hand (*Actions → x-upstream-release → Run workflow*).

**Security.** The token works only on `wgtunnelx` and has only two permissions. If it leaks, revoke it (*Fine-grained tokens → the token → Delete*) and create a new one.

### 5. First release

*Actions → x-release → Run workflow*, with the *bump* box unchecked: you get `X.Y.Z-x.1` for the current WG Tunnel version (`5.8.2-x.1` for this repository). From then on everything runs by itself.

## How the automation works

1. On its schedule (every 15 minutes on paper, every few hours in practice, see below) `x-upstream-release` calls `GET /repos/wgtunnel/android/releases/latest`. This endpoint doesn't return drafts or pre-releases; on top of that, the workflow checks that the tag looks like `X.Y.Z`.
2. If there's no fork release for that version yet, the tag is merged into `main` (`scripts/upstream-sync.sh`):
   - upstream workflows deleted in the fork stay deleted, new ones are removed;
   - in files that carry fork hooks, the upstream version is taken and the hooks are applied again (`scripts/apply-hooks.py`);
   - `xRevision` is reset to 1.
3. The release job waits for approval if the `release` environment has required reviewers (*Settings → Environments → release*): GitHub emails the reviewer, and the job starts after *Review deployments → Approve*. Upstream code is built with the signing key within reach, so look at the upstream release before approving. Without reviewers on the environment the job starts right away.
4. Tests → validation of the generated configs against a real Xray-core with the runetfreedom databases → signed `standaloneRelease` build.
5. Only after a successful build: push to `main`, a commit with the release's `CHANGELOG.md` entry (see "Changelog" below), tag `X.Y.Z-x.1`, and a release with the APKs (`arm64`, `armv7`, universal), `SHA256SUMS`, the certificate fingerprint and the upstream release notes. The release is marked *latest*, and installed copies offer to update.

The schedule says every 15 minutes, but GitHub runs it far less often: from December 3 to 12, 2026 a scheduled run came every 6–17 hours, lately about twice a day. So the delay between an upstream release and the approval request ranges from minutes to most of a day: WG Tunnel 5.11.0 was picked up 17 minutes after it came out, 5.10.1 after more than 6 hours, 5.13.0 after 4.5 hours, and 5.10.0 and 5.12.0 were started by hand before any scheduled run picked them up (3.5 hours and an hour after they came out). If no approval request arrives within an hour, run *Actions → x-upstream-release → Run workflow* with the *upstream_tag* field empty. A scheduled run that starts meanwhile waits for the manual one (they share a concurrency group), then finds the release already out and stops: 5.12.0 had one like that.

## Checking an upstream release locally

Before approving the release job, you can run the same merge on your machine and build it. The script works on Linux and macOS and needs `git` with `user.name`/`user.email` set (it commits) and `python3`. Commit or set aside your changes to tracked files first: when hooks can't be applied, the script undoes the merge with `git reset --hard`.

```sh
git switch -c x/sync-X.Y.Z main
scripts/upstream-sync.sh X.Y.Z
echo $?    # 0: merged; 2: conflicts, the merge is undone
```

The script adds the `upstream` remote if it's missing, fetches the tag as `upstream/X.Y.Z` and makes two commits: "Merge upstream WG Tunnel X.Y.Z" and "chore(x): prepare X.Y.Z-x.1" (upstream workflows removed, hooks applied, `xRevision=1`). Only tracked files go into the commits, so untracked files in your working copy (logs, downloaded libraries) stay out. With exit code 2 nothing changes; merge by hand as described in the next section. A line like `FAILED <file>: ... not found` means upstream rewrote the code a hook is anchored to: teach the hook the new form in `scripts/apply-hooks.py`, commit that, and run the script again. In 5.13.0 upstream built the logcat command with `ProcessBuilder` instead of a string, and the logcat hook had to learn the new form of the `--pid` filter.

The build needs the JDK version from `jdk` in `gradle/libs.versions.toml` and an Android SDK with the platform set by `compileSdk`/`compileSdkMinor` there; point Gradle at the SDK with `ANDROID_HOME` or `sdk.dir` in `local.properties`:

```sh
./gradlew :xray:testDebugUnitTest :app:assembleStandaloneDebug
```

To release your merge, fast-forward `main` to it and push. The release job then finds the upstream tag already merged and goes straight to the build. Two things to watch:

- If a run for an earlier upstream version is still waiting for approval, cancel it (*Actions → the run → Cancel workflow*), so that only the latest version is released.
- The release description carries only the notes of the upstream release it's built on. When an upstream version is skipped, summarize it in `docs/release-notes/X.Y.Z-x.1.md`.

## When something goes wrong

The workflow opens an issue, and the repository owner sees it (with an email notification).

Before December 12, 2026 no issue was opened. The merge step adds a git remote named `upstream`, `gh` prefers it over `origin`, so the report steps tried to open the issue in `wgtunnel/android` and failed with "Resource not accessible by integration" (5.13.0 hit this when its first build failed). The workflow now sets `GH_REPO` to the fork's repository. If a run fails and no issue shows up, look at the log of its *Report merge conflicts* or *Report failure* step.

**"Upstream X.Y.Z needs a manual merge".** Upstream changed code that overlaps with the fork outside the known hooks.

```sh
git fetch https://github.com/wgtunnel/android.git tag X.Y.Z
git merge X.Y.Z                 # resolve the conflicts
python3 scripts/apply-hooks.py  # are the hooks in place?
./gradlew :xray:testDebugUnitTest :app:assembleStandaloneDebug
git push
```

Then *Actions → x-upstream-release → Run workflow* (the tag field can stay empty).

**"WG Tunnel X build for upstream X.Y.Z failed".** The merge went through, but the build or the tests didn't. Most often upstream changed an API that the fork's code relies on (in 5.11.0 upstream split its general settings: `TunnelBackendProvider` got a new parameter and the theme moved to `DisplaySettings`, which broke `XrayModule` and `RoutingViewModel`; the local check from "Checking an upstream release locally" caught it before approval; in 5.13.0 upstream moved from Timber to Kermit and dropped Timber and `kotlinx-coroutines-android` from the version catalog, and its own debug build stopped compiling because LeakCanary was turned off but its config provider stayed, so the fork got its own logging wrapper and a workaround in `app/wgtunnelx.gradle`). Fix the code in `main` and run the workflow by hand. If the *Build* log ends with a download error such as `Received status code 429 from server: Too Many Requests` from a Maven repository, the code is fine: open the run and click *Re-run failed jobs*; the job waits for approval again. That's how the first build of 5.13.0 failed. If the Xray config validation failed, look at the log of the *Validate generated configs* step.

**The schedule stopped running.** *Actions → x-upstream-release → Enable workflow*. It rarely comes to that: the workflow keeps itself alive once a day.

## Updating Xray-core

Once a week `x-update-xray` checks for [2dust/AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) releases. A new version is committed to `main` (`xray/libxray.version` and `xray/libxray.sha256`) only if the tests and `xray run -test` pass, and it ships with the next release. To release it right away, run `x-release`.

AndroidLibXrayLite tags don't always match Xray-core: it is sometimes rebuilt for its other dependencies (v26.11.26 and v26.12.2 are both Xray-core v26.11.9 with newer dependencies). `scripts/xray-core-version.sh` reads the Xray-core commit from the AndroidLibXrayLite `go.mod` and finds the Xray-core release on it; `scripts/fetch-xray.sh` downloads that release for the config validation, or builds Xray-core from source with Go when no release points at the commit. The release description and `CHANGELOG.md` name that Xray-core version, not the AndroidLibXrayLite tag.

The commit `x-update-xray` pushes doesn't start `x-ci`: GitHub doesn't run workflows for pushes made with `GITHUB_TOKEN`. That's fine, since `x-update-xray` ran the same tests and config validation before committing.

**Security fixes in the library.** Read the AndroidLibXrayLite release (or the `go.mod` diff against the previous version) and, if it fixes vulnerabilities, release it right away instead of waiting for WG Tunnel: commit `docs/release-notes/<version>.md`, then run `x-release` with *bump*. Name the AndroidLibXrayLite version and the fixes in the notes: when Xray-core stays the same, the first line of the release and the `CHANGELOG.md` entry look just like the previous release's. That's how 5.10.0-x.2 came out: AndroidLibXrayLite v26.12.2 on the same Xray-core v26.11.9, with fixes for CVE-2026-116591 (zstd) and GO-2026-6278, a day after 5.10.0-x.1.

## Releasing fork changes

*Actions → x-release* with the *bump* box checked: `5.11.0-x.1` → `5.11.0-x.2`. The version code grows as `upstreamVersionCode × 100 + xRevision`, so any fork release updates cleanly over any other. Unlike `x-upstream-release`, it doesn't wait for approval in the `release` environment: it builds only what is already in `main`, so the release is out a few minutes after the run starts (about five for 5.11.0-x.2). That's how 5.11.0-x.2 came out, the same day as 5.11.0-x.1: a fix in `main`, its notes file, then `x-release`.

**What's new.** Before running `x-release`, commit `docs/release-notes/<version>.md` (for example `docs/release-notes/5.11.0-x.2.md`) with a short list of changes. The release description gets it right after its first line. To change the description of a release that is already out, edit the file in `main` and run *Actions → x-release-notes* with that version: the section is replaced, not added a second time. Delete the file and run the workflow again to remove the section.

**Changelog.** Every release adds its own entry to [`CHANGELOG.md`](../CHANGELOG.md): before tagging, `scripts/changelog.sh` writes the entry (date, WG Tunnel and Xray-core versions, and the notes file as the list) and pushes it to `main`, so the tag includes it. Without a notes file the entry only links the WG Tunnel release; to add details later, commit the notes file and run *x-release-notes*, which refreshes the entry too and keeps its date. You can also fix an entry by hand in `CHANGELOG.md`: if the version has no notes file, the script keeps the entry's text when it runs again.
