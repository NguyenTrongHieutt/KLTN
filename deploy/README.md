# deploy

The local development stack of vibefix: four services, each published on localhost only.

| Service | Address | What it is |
|---|---|---|
| `frontend` | <http://localhost:5173> | Vite dev server on `frontend/` (Node 24), hot reload; `/api` is proxied to `backend` |
| `backend` | <http://localhost:8080> | Spring Boot, profile `dev`; Swagger UI at `/swagger-ui/index.html`, health at `/actuator/health`; uploads on the volume `files` |
| `postgres` | `localhost:5432` | PostgreSQL 18, database `vibefix`, volume `pgdata` |
| `mailpit` | <http://localhost:8025> | Catches every email the backend sends (SMTP on `localhost:1025`); nothing leaves the machine |

```text
compose.yaml          the four services
compose.integrations.yaml  the dev GitHub Apps and VNPay merchant for the backend (checkpoint 1, below)
.env.example          the IDs compose.integrations.yaml and compose.yaml read from deploy/.env (ignored by git)
postgres/initdb/      creates the roles and the database on an empty volume
dev-secrets.sh        creates the local secret files in deploy/secrets/ (ignored by git)
customer/             Spike S6: vibefix.yml, the workflow a Customer adds to the Source Repository (below)
runner/               Spike S6: s6-copy.yml, which the probe writes to vibefix-dev/vibefix-runner (below)
later/                the production shape and CI, parked until the dev environment works (below)
```

## Start and stop

Requirements: Docker Desktop with Compose v2, and Git Bash on Windows. From the repository root:

```sh
bash deploy/dev-secrets.sh                                     # once; keeps existing files
docker compose -f deploy/compose.yaml up -d --build --wait
```

The first start takes a few minutes (Maven build, `npm ci`). Then:

- Frontend changes reload in the browser by themselves (the container polls the mounted folder).
- Backend changes need a rebuild: `docker compose -f deploy/compose.yaml up -d --build backend`.
- After `package-lock.json` changes, restart the frontend: `docker compose -f deploy/compose.yaml restart frontend`
  (it runs `npm ci` again only then).
- Logs: `docker compose -f deploy/compose.yaml logs -f backend` (or `frontend`, `postgres`, `mailpit`).

Stop with `docker compose -f deploy/compose.yaml down`; add `--volumes` to delete the database and
the frontend's `node_modules` volume.

## Connecting to the database

Host `localhost`, port `5432`, database `vibefix` (DBeaver, pgAdmin, psql). The passwords are the
files in `deploy/secrets/` (`cat deploy/secrets/db-app-password`):

| User | Password file | Use it for |
|---|---|---|
| `vibefix_app` | `db-app-password` | what the application sees: data only (SELECT, INSERT, UPDATE, DELETE) |
| `vibefix_migrator` | `db-migrator-password` | owns every schema; Flyway migrates as this role |
| `postgres` | `db-superuser-password` | superuser; vibefix never uses it |

Change the schema only through Flyway migrations (`backend/src/main/resources/db/migration`), never
by hand: `MigrationConventionsTest` and the application's validation compare against them.

## Secret files

Database credentials are files, never environment variables (AD-22). Compose mounts each file at
`/run/secrets/<name>`, and the application refuses to start when one of its secret properties is
set as an environment variable or a JVM system property. `dev-secrets.sh` creates the files with
random values and keeps existing ones, because the database volume already holds those; `--force`
replaces them, after which the volume must be deleted too (`down --volumes`). Never commit a secret
file: `secrets/` is in `.gitignore`.

After pulling a change that adds a secret (Story 1.16 added `identity-person-signal-key-1`, the key
of the person-link signals; Story 19.1 added `google-oauth-client-id` and `google-oauth-client-secret`), run
`deploy/dev-secrets.sh` again: it creates only the missing files, and the stack needs every
mounted file to exist, even an empty one.

## Signing in with Google locally

Since Story 19.1 users sign in with Google only (FR-1, AD-19, AD-25), through a Google OAuth client
of the dev environment. Until it exists, the two files `secrets/google-oauth-client-id` and
`secrets/google-oauth-client-secret` stay empty, and the "Đăng nhập bằng Google" button on
http://localhost:5173/dang-nhap answers that sign-in is not set up. Production refuses to start
without them.

1. In the Google Cloud console, in a project of the dev environment, open APIs & Services ›
   OAuth consent screen (Google Auth Platform):
   - User type: External, publishing status **Testing**, so only the listed test users can sign in.
   - Scopes: none beyond the defaults; vibefix asks for `openid`, `email`, and `profile` only.
   - Test users: the Gmail accounts that will sign in, for checkpoint 1 its three accounts.
2. Under Credentials (Clients), choose Create credentials › OAuth client ID:
   - Application type: Web application.
   - Authorized JavaScript origins: none needed.
   - Authorized redirect URI: `http://localhost:5173/login/oauth2/code/google` (Vite forwards
     `/login/oauth2` to the backend, so the callback is the SPA's origin).
3. Copy the Client ID into `secrets/google-oauth-client-id` and the Client secret into
   `secrets/google-oauth-client-secret`. Write each value without a trailing newline (the files are
   read-only: `chmod 644` them first, and `chmod 444` after).
4. Restart the backend: `docker compose -f deploy/compose.yaml up -d --force-recreate backend`.
   On a checkpoint 1 stack, pass `-f deploy/compose.integrations.yaml` too, or the backend loses the
   Apps and VNPay.

The ID token is checked by Spring against Google's keys, issuer, audience, and nonce, and the
account is keyed by Google's subject (`sub`), never the email. vibefix keeps no Google token and no
picture; it keeps the Google subject, the Google name, and the verified Google email address, where
notifications are emailed.
An address Google has not verified is refused with "email chưa xác minh". The first sign-in opens
PUB-3 "Chào mừng"; accepting N-10 there opens the `identity.link_github` to-do. To try a locked
account, set it in the database:
`UPDATE identity.account SET locked_at = now(), lock_reason = '...' WHERE google_email = '...'`.

Accounts created before Story 19.1 carry a GitHub ID and no Google subject, so they can no longer
sign in. Resetting the dev database removes them (an author action, not done by any story):
`docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml down -v`.

## Linking GitHub locally

GitHub signs nobody in (Story 19.1): `/oauth2/authorization/github` returns to PUB-2. Since Story
19.2 a signed-in account links its GitHub account through this OAuth App, from ACC-2
(`/ho-so/xac-minh`) or from the GitHub gate on CUS-3 step 2. Its two files
`secrets/github-oauth-client-id` and `secrets/github-oauth-client-secret` stay mounted, and
production still refuses to start without them. Without them, ACC-2 says linking is not set up.

1. On GitHub, under the `vibefix-dev` organization's Settings › Developer settings › OAuth Apps (or
   your own account's, while that organization does not exist yet), choose New OAuth App, or open
   the existing dev app:
   - Homepage URL: `http://localhost:5173`
   - Authorization callback URL: `http://localhost:5173/link/oauth2/code/github` (Vite forwards
     `/link/oauth2` to the backend). **Author action for Story 19.2:** an app made before it has
     `http://localhost:5173/login/oauth2/code/github` here; change it to the new address. An OAuth
     App has one callback URL, and GitHub refuses a `redirect_uri` that is not that address or a
     path under it.
2. Copy the Client ID into `secrets/github-oauth-client-id`, then generate a client secret and copy
   it into `secrets/github-oauth-client-secret`. Write each value without a trailing newline (the
   files are read-only: `chmod 644` them first, and `chmod 444` after).
3. Restart the backend: `docker compose -f deploy/compose.yaml up -d --force-recreate backend`.
   On a checkpoint 1 stack, pass `-f deploy/compose.integrations.yaml` too, or the backend loses the
   Apps and VNPay.

The app asks only for `read:user` and `user:email` (FR-80), with PKCE and a `state` bound to the
session. Since Story 23.5d (R31) the link keeps identity only, as Google's sign-in does: as soon as
GitHub issues a token, the callback asks for the whole grant to be revoked on GitHub
(`DELETE /applications/{client_id}/grant`, through the `identity.revoke_oauth_grant` operation, which
carries the token sealed with `secrets/identity-token-key-1` until it runs), reads the person with
it once, and stores it nowhere. So a link made since this story leaves vibefix authorized on nobody's
GitHub account, and linking again shows GitHub's consent screen again. Revocations queued before this
story for one token alone were changed by its migration to revoke the whole grant. Repositories are
read through the Source App, never with this token. No token is held any more, so an unlink or an
account's deletion has nothing to revoke; a person who linked before this story can remove vibefix on
GitHub under Settings › Applications.

**Author action for Story 23.5d:** the dev OAuth App's authorizations granted before this story (the
tokens vibefix used to keep, which its migration deleted without revoking them) stay listed on your
GitHub account, and on any test account that linked, until you revoke them there: Settings ›
Applications › Authorized OAuth Apps, then Revoke on the dev app. Nothing in vibefix holds them.

## The first Administrator

Administrators sign in on `/quan-tri/dang-nhap` with an email, a password, and a code from an
authenticator app (FR-2, AD-19); no page links there. Create the first one with the bootstrap CLI,
which runs the backend image under the `cli` profile (no web server, no pollers) and refuses once
any Administrator exists:

```sh
docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli backend   --vibefix.cli.command=create-first-administrator --email=ten@vibefix.test --name="Tên của bạn"
```

It asks for the password twice (12 characters or more), then prints the TOTP secret and its
`otpauth://` URI once: add it to an authenticator app (Google Authenticator, Microsoft
Authenticator, 1Password) right away, because it is never shown again. Without a terminal, pass
`--password-file=<path inside the container>` or the `VIBEFIX_ADMIN_PASSWORD` variable instead.

Five wrong sign-ins within 15 minutes lock that email for 15 minutes and alert the other
Administrators. An Administrator session ends after 30 minutes without a command, or 8 hours after
sign-in; ADM-1's automatic refresh does not keep it open.

## The end-to-end path (checkpoint 1)

Checkpoint 1 runs the context-roles path on a test repository with three users and a one-member Crew:
Google sign-in and GitHub linking, intake, an Assessment Job, a Code Job with two Milestones, each
Milestone's split (confirmed by the Crew member, or decided by an Administrator), and closure with a
Final Merge. Roles belong to each Job, never to an account. Beyond the stack above it needs the dev
Google client ("Signing in with Google locally"), the dev GitHub OAuth App with its linking callback
("Linking GitHub locally"), the dev Platform App, the dev Source App ("The Source App on the dev stack",
below), and the dev VNPay sandbox merchant. Since Stories 23.6a and 23.6b the Source Repository of a Code
Job may be private: the Customer's own Actions run the J7 copy, and vibefix reads the repository only
through their own Source App installation.

A database from before Epics 19–22 cannot run this path: its accounts have no Google subject, and Story
22.4's ledger check stops the backend at boot while `RELEASE_HELD` rows remain. Reset it first (an
author action): `docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml down -v`.

1. **Give the backend the three accounts.** Copy `.env.example` to `deploy/.env` and fill in the App
   IDs (the Source App's too, `VIBEFIX_SOURCE_APP_ID`), the Platform App's installation ID on `vibefix-dev`,
   and the VNPay terminal code. The keys stay in `deploy/secrets/` as `github-platform-app-key.pem`,
   `github-source-app-key.pem`, and `vnpay-hash-secret`. Then start the stack with both files:

   ```sh
   docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml up -d --build --wait
   ```

   Pass both files to every later `up` too; `up` with `compose.yaml` alone drops the accounts again.
2. **Relay each VNPay IPN by hand.** VNPay cannot reach localhost, and the IPN is the only request from
   outside that changes a Payment Order (AD-14). A payment whose IPN is not relayed is still found: at
   the order's expiry the backend asks VNPay itself (see "An order at its expiry" under Spike S2), so
   the order is applied about 16 minutes after it was made. After paying, VNPay sends the browser to
   `http://localhost:5173/thanh-toan/<order>?vnp_…`; the return carries the same signed fields as the IPN.
   Within 15 minutes of creating the order, open the same query on the backend, which answers
   `{"RspCode":"00",…}`:

   ```text
   http://localhost:8080/webhooks/vnpay/ipn?vnp_Amount=…   (everything after the "?" of the return address)
   ```

3. **Wait for the sweeps instead of webhooks.** No GitHub webhook reaches localhost unless "Webhooks in dev"
   below is set up. Accepted
   invitations and organization drift are read back every 10 minutes (`vibefix.repo.grant-sweep`,
   `vibefix.repo.platform-sweep`). Pushes to the Working Repository need no webhook: vibefix reads the
   Working head live when the Mentor hands over, and compares heads only at acceptance (Story 23.2). Without the
   webhooks, every GitHub Actions run (the J7 copy, a handover copy, the Final Merge) resolves only at its 15-minute
   Deadline (Story 24.5a).
4. **Use four accounts, one browser profile each.** A browser holds one vibefix session, and one
   signed-in GitHub account, at a time:
   - three users, each with their own Google account (a test user of the dev Google client) and their
     own linked GitHub account: the Customer, who owns the Source Repository and has admin rights on
     it (since Epic 23 a private Source is the case to test); the Mentor and the Crew member, two
     GitHub accounts that are not members of `vibefix-dev` (a member gets access without an
     invitation, which alerts Administrators), each with two-factor authentication on and never a
     contributor to the Source Repository;
   - an Administrator, created with the bootstrap CLI ("The first Administrator", above).

   No two accounts may share an email address, whether a Google address, a verified GitHub email, a
   school email, or the Administrator's: a shared address is a person-link signal, so bids, Crew
   Applications and picks refuse with `CONFLICT_OF_INTEREST`, and an Administrator who shares one cannot
   take the case. Student verification is optional and gates nothing (`ten@truong.test` is a seeded
   school domain, and the code arrives in Mailpit). Verified on LinkedIn waits on Spike S5 and is not
   needed.
5. **Clean up after a run.** The Intermediary and Working Repositories are **private** repositories in
   `vibefix-dev` (Epic 23); delete them by hand. A deletion also happens on its own 30 days after the Job
   ends, through the `repo.repository_deletion` Deadline. After the Final Merge, GitHub lists the Crew
   member (and the Mentor, if they committed) among the Source Repository's contributors, so the next run
   needs another test repository.

**Epic 23 changed this path.** Since the private-repository redesign (sprint change proposal 2026-11-12),
both platform repositories are private copies in the one organization, the J7 copy and the Final Merge run
on the Customer's own GitHub Actions from the published `deploy/customer/vibefix.yml`, handover copies run
on `vibefix-dev/vibefix-runner`, every run gets its token from vibefix's OIDC exchange and has it revoked,
vibefix scans no code, and there is no ZIP. The sections "Actions exchange on the dev stack (Story 23.4)"
and "The Source App on the dev stack (Story 23.5)" below set up the parts this path needs. The step-by-step
run of the whole private path on real GitHub is the planning artifacts'
`implementation-artifacts/private-path-run-guide.md` (Story 23.12, in Vietnamese, outside this repository),
which replaces the GitHub sections of their Checkpoint 1 guide.

## Spike S1: the admin check for organization-owned repositories

**Historical:** S1 closed on 2026-10-19 (organization-owned repositories are accepted through
AD-13's path), and since Story 23.5 the admin check reads through the Source App. The probe is kept
only to repeat the experiment.

Story 1.14 asks whether a Customer's GitHub token sees `permissions.admin` on a repository owned by
an organization (AD-13, S1). Only the author can run it, on GitHub, with the dev OAuth App
registered ("Linking GitHub locally" above). Since Story 23.5d vibefix keeps no GitHub token, so the
probe never reads one from storage: it reads with the token in the process environment variable
`VIBEFIX_SPIKE_S1_TOKEN` only (never a `--` argument), and never prints it. That token must be a
user token of the dev OAuth App, obtained by hand through that app's web flow: authorize the app in
the browser, then exchange the code at `https://github.com/login/oauth/access_token` with the app's
client ID and secret. vibefix's own linking cannot give you one any more, since it revokes the grant
at once, and another app's token (such as the GitHub CLI's) would not test this app's access.

1. In `vibefix-dev`, create four public test repositories:
   - one owned by your own GitHub user (`<you>/s1-user`);
   - `vibefix-dev/s1-open`, with the organization's OAuth app access restrictions **off**;
   - `vibefix-dev/s1-restricted`, the same check after you turn restrictions **on** (Settings →
     Third-party access → OAuth application policy), without approving the dev OAuth App;
   - `vibefix-dev/s1-member-admin`, where a second GitHub account that is **not** an organization
     owner has the admin role on that repository only.
2. Get a dev OAuth App user token by hand, as above, for each account you want to test.
3. Run the probe for each account. Set the token without echoing it or leaving it in your shell
   history, then pass the variable by name. The probe reads the repositories with that token and
   prints the owner type, the HTTP status, and `permissions.admin`; it never prints the token.

   ```sh
   read -rs VIBEFIX_SPIKE_S1_TOKEN && export VIBEFIX_SPIKE_S1_TOKEN
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -e VIBEFIX_SPIKE_S1_TOKEN backend   --vibefix.cli.command=spike-s1 --repo=<you>/s1-user --repo=vibefix-dev/s1-open --repo=vibefix-dev/s1-member-admin
   unset VIBEFIX_SPIKE_S1_TOKEN
   ```

   Turn the restrictions on, then run it again with `--repo=vibefix-dev/s1-restricted`.
4. As the non-owner repository admin, try to install the Customer-facing App on `s1-member-admin` only,
   and note whether GitHub allows it or asks an organization owner (SG-21). That App is the Source App
   ("The Source App on the dev stack", below); if it does not exist yet, record that this check waits for it.
5. Record the results, and the decision they lead to, in the spine's memlog: accept
   organization-owned repositories through the AD-13 path, or refuse them with
   `ORG_REPO_UNSUPPORTED`. A result that contradicts AD-10 or AD-13 goes to `bmad-architecture`
   before Epic 2's registration story starts.

## Spike S4: the Platform App runs the repository mechanism

Story 2.1 asks whether the Platform App can do everything AD-10 and AD-11 rely on: copy a public
repository that has `.github/workflows/` into the organization, fork it several times there, push a
`handover/*` branch, invite a collaborator with read and raise them to write, read the
organization's settings, and protect the default branch with a ruleset (S4, SG-17, SG-21). Only the
author can run it, on GitHub, as an owner of `vibefix-dev`.

1. **Register the dev Platform App** (Settings → Developer settings → GitHub Apps, owned by
   `vibefix-dev`), with AD-10's permissions and nothing more (as of 2026-11-12, Story 23.3):
   - repository: Actions, Administration, Contents, Pull requests, and Workflows **write**; Metadata **read**;
   - organization: Administration and Members **read**;
   - events: `pull_request`, `repository`, `member`, `membership`, `organization`, `meta`, and since Story 24.5a
     `workflow_run` ("Webhooks in dev" below). S4 ran with
     `push` and `repository_ruleset` too; the private copies dropped both (AD-12), and the daily
     configuration check now reports either one as a difference.

   Generate a private key and save it, unopened by anything else, as
   `deploy/secrets/github-platform-app-key.pem` (the folder is ignored by git). Install the App on
   `vibefix-dev` with **Only select repositories**, and note the App ID and the installation ID
   (the number at the end of the installation's settings URL).
2. **Pick a public source repository** that has at least one file in `.github/workflows/`, for
   example one of your own.
3. **Run the probe.** It mints one installation token per check, narrowed to that check's
   repository and permissions, revokes it after, and never prints it. `--collaborator` is a second
   GitHub account of yours that is a member of `vibefix-dev` but not an owner.

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro backend --vibefix.cli.command=spike-s4 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --source=<owner/name> --collaborator=<second account> --forks=3
   ```

   Each check prints `OK`, `FAIL`, or `SKIPPED` with GitHub's status. The created repositories
   (`s4-…-intermediary` and its `-working-n` forks) stay for you to inspect; nothing is deleted.
4. **Check the ruleset against a member.** Accept the invitation as the second account, create a
   fine-grained personal access token for it with Contents write on the Intermediary Repository, save it
   as `deploy/secrets/s4-member-token`, and run the member checks. This token is the probe's input
   for this check only; the platform itself never uses a personal access token (AD-10).

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro -v ./deploy/secrets/s4-member-token:/run/secrets/s4-member-token:ro backend --vibefix.cli.command=spike-s4 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --intermediary=<s4-…-intermediary> --member-token-file=/run/secrets/s4-member-token
   ```

   The member first pushes to `s4-member-control`, a branch no ruleset guards: it must read
   `accepted`, or the token cannot write there and the refusals that follow prove nothing. Every
   other attempt (direct push, force push, deletion, `handover/*` push) should read `refused`.

   GitHub shows a ruleset's bypass actors only to a token with Administration write, so check 6
   reads them with one and reports whether the read-only token saw them. Forks are requested with a
   token not narrowed to the Intermediary Repository, because GitHub forks for an App only when it
   has every repository at the destination. The JGit `/nonexistent/.config/jgit` errors in the log
   are harmless (the image's user has no home); `-e XDG_CONFIG_HOME=/tmp` silences them.
   A pending invitation keeps the permission it was sent with, so step 3's raise does not reach it;
   AD-11 raises only after acceptance. Accept the invitation as the collaborator
   (`https://github.com/vibefix-dev/<s4-…-intermediary>/invitations`), then raise them:

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -e XDG_CONFIG_HOME=/tmp -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro backend --vibefix.cli.command=spike-s4 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --intermediary=<s4-…-intermediary> --collaborator=<second account>
   ```

   Check 13 expects the raise to answer 204, no invitation left, and `role_name=write` read back with a
   read-only token.
5. **Repeat with "All repositories"**: change the installation's repository access, run step 3
   again with another `--prefix`, and note whether any result changed (SG-21).
6. **Check the registrations** (SG-20): register the dev Source App too ("The Source App on the dev
   stack", below), then run the tagged suite. It fails if either App's permissions or events differ from
   AD-10's list. `GET /app` never lists the global `meta` event, even when the App subscribes to it, so
   check the Meta box on the Platform App's "Permissions & events" page by eye.

   ```sh
   VIBEFIX_DEV_PLATFORM_APP_ID=<id> VIBEFIX_DEV_PLATFORM_APP_KEY_FILE=../deploy/secrets/github-platform-app-key.pem VIBEFIX_DEV_SOURCE_APP_ID=<id> VIBEFIX_DEV_SOURCE_APP_KEY_FILE=../deploy/secrets/github-source-app-key.pem ./mvnw -B test -Pvibefix-dev
   ```

   Story 23.9b retired the third App this step used to register, and the only call that could uninstall it
   went with it, so nothing in the code can. It is an author action on GitHub: uninstall it from both dev
   Customer accounts and delete the App, then delete its `.pem` key file from `deploy/secrets/` and its
   `_APP_ID` line from `deploy/.env` — each named after the App, beside the Platform App's and the Source
   App's, and neither in git.
7. **Record the outcome** of every check, and of the "All repositories" run, in the spine's memlog.
   An operation that fails goes to `bmad-architecture` before Epic 7, because AD-10 and AD-11
   depend on it; then tell Amelia, who records it and closes Story 2.1.

## Code Job setup on the dev stack (Story 7.2)

When Milestone 1 of a Code Job is paid, vibefix sets up its repositories under the Job's busy marker.
It checks the Source Repository again through the Customer's Source App (Story 23.5: the binding, the
admin right, and the published `vibefix.yml`) and reads its default branch's head through the GitHub API
(vibefix scans no code, Story 23.1). Before it creates anything, it reads the
organization, the runner, and the Platform App's installation back (Story 23.3). Then it creates
`job-…-intermediary` and `job-…-working` in `vibefix-dev` as two **private** repositories (Wiki, Issues,
Projects, Discussions, and forking off), reads each one's settings back, including Actions disabled by the
organization's policy, and only then pushes that commit into each, keeping its ID. There is no fork and no
ruleset: GitHub Free takes none on a private repository, so the sweep reads the Intermediary's
collaborators and invitations instead. JOB-H shows the three steps.

**The runner is required.** Set `VIBEFIX_GITHUB_RUNNER_REPOSITORY=vibefix-runner` in `deploy/.env` and keep
`vibefix-dev/vibefix-runner` as Spike S6 left it: private, holding only `.github/workflows/s6-copy.yml` on
`main`, with no collaborator or invitation, and the only repository the organization's Actions policy
("Selected repositories") lists. Since Story 23.4 that file must also be an accepted blob
(`vibefix.github.exchange.accepted-blobs`): copy `deploy/runner/s6-copy.yml` there unchanged whenever it
changes, as Spike S6's part b does. Unset or drifted, every new Setup waits 15 minutes and looks again, and
the 10-minute sweep alerts Administrators with `github.platform_drift`.

On the dev stack this needs the Platform App configured for the backend, as for Spike S4:
`vibefix.github.platform-app.id`, `installation-id`, and `key-file`, with the key mounted read-only from
`deploy/secrets/`; `compose.integrations.yaml` does this ("The end-to-end path", below). Without them
every attempt fails with `GITHUB_UNAVAILABLE`. After the retries, the
operation waits in ADM-7's failed queue (Thao tác lỗi), and an Administrator retries it there once the
App is configured.

- **A block** (the Source App uninstalled or on the wrong repositories, `vibefix.yml` removed or changed, or
  lost admin rights) stops the start and tells the Customer and the Mentor why. The Customer fixes it and
  taps "Thử lại" on JOB-H. Since Story 23.6 the copy runs on the Customer's own Actions from the published
  `vibefix.yml`, so a dev run needs the Source App installed on the test repository and that file in place;
  the repository itself may be private.
- **The copies are private repositories** in the organization. Every pull-request call holds Contents read,
  which GitHub needs on a private repository. Nothing clones them any more: the handover copy runs on the
  runner's Actions (Story 23.8), the Final Merge on the Customer's own (Story 23.9), and the 30-day deletion
  deletes both repositories without building anything first (Story 23.10). Delete them by hand after a dev
  run.
- **Invitations follow (Story 7.3).** The Mentor and each active Crew member are invited to the Working
  Repository with read. Each accepts on GitHub, with two-factor authentication on. vibefix reads
  acceptance back every 10 minutes (`vibefix.repo.grant-sweep`), or at once on a `member` webhook.
- **Verify** runs once everyone is ready. It raises them to write, reads it back, and only then is the
  Job Active.
- **A `vibefix-dev` member** is added by GitHub without an invitation. Administrators are alerted;
  remove the person from the organization.
- **Pushes to the Working Repository are neither scanned nor tracked (Stories 23.1, 23.2).** The team keeps
  working while the Customer reviews a handover. Only the acceptance merge compares, through GitHub's
  `sha` on `handover/{id}`: a 409 there voids the handover (M3) and alerts Administrators, and M3 or a
  revision (M4) closes the older pull request with a comment and "(lần n)" in its title, keeping its
  branch. vibefix scans no code: the Mentor keeps the team's secrets out.

## Actions exchange on the dev stack (Story 23.4)

GitHub Actions runs get their token from the backend's exchange, `POST /github/actions/exchange` (AD-44).
Before each dispatch the backend checks the target's workflow file on its default branch against
`vibefix.github.exchange.accepted-blobs` and records a correlation (a random UUID, in the run's title). The
run trades its OIDC ID token once for a Platform App token narrowed to the correlation's repositories, and a
30-second poller revokes it when the run completes, or 15 minutes after issue. A refusal after the ID token is
verified is audited and alerts Administrators (`github.exchange_refused`). Tokens live only in memory: a
backend restarted while one is out marks it `REVOKE_UNKNOWN` and alerts once, and GitHub expires it within
the hour.

GitHub's runners reach the dev stack through a cloudflared quick tunnel, which ends TLS at Cloudflare, so
the short-lived tokens pass through it. The tunnel points at port 8098, where the backend serves the
exchange, the run report and, since Story 24.5a, `POST /webhooks` ("Webhooks in dev" below), and answers 404 to
anything else, never at 8080.

1. **First, replace the runner's workflow.** Story 23.4 changed both published workflows (they post to
   `/github/actions/exchange`), so their blobs changed. On `vibefix-dev/vibefix-runner`, replace
   `.github/workflows/s6-copy.yml` on `main` with `deploy/runner/s6-copy.yml`, unchanged (in PowerShell,
   `Get-Content deploy/runner/s6-copy.yml -Raw | Set-Clipboard`, then edit the file on GitHub, Ctrl+A, Ctrl+V,
   commit to `main`; Spike S6's part b also writes it). Until then the 10-minute sweep alerts
   `github.platform_drift` for the runner's `s6-copy.yml` blob, new Setups wait, and `runner-dispatch` is
   refused with `WORKFLOW_MISMATCH`: both are expected. The Customer's copy of `vibefix.yml` in `s6-source` is
   stale the same way (it posts to the spike's old `/exchange`), so replace it there too before a Customer's
   run uses this exchange.
2. Start the tunnel in its own window, and keep it running:
   ```
   cloudflared tunnel --no-autoupdate --url http://localhost:8098
   ```
   It prints `https://<words>.trycloudflare.com`, a new one each start.
3. Put it in `deploy/.env` as `VIBEFIX_GITHUB_EXCHANGE_PUBLIC_URL=https://<words>.trycloudflare.com` (no path),
   and recreate the backend so it reads it (PowerShell, in `D:\KLTN\vibefix`):
   ```
   docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml up -d --build --wait backend
   ```
   Only the `dev` profile uses it; `prod` refuses to start with it set.
4. Dispatch a handover copy on the runner with `runner-dispatch`, naming two repositories of `vibefix-dev`
   without their owner, for example a Job's Working and Intermediary Repositories:
   ```
   docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli backend --spring.flyway.enabled=false --vibefix.cli.command=runner-dispatch --source=<working> --source-branch=main --from-sha=<earlier commit> --sha=<commit on it> --target=<intermediary> --target-branch=handover/<uuid>
   ```
   It records the correlation, dispatches `s6-copy.yml`, prints the correlation and the run, and exits. The
   running backend exchanges the run's ID token and revokes the token once the run completes; the Audit
   Log shows `github.exchange_issued` and `github.exchange_revoked`. Exit code 1 means refused (not `dev`, no
   runner, a repository not found, the runner's `s6-copy.yml` not accepted, or GitHub's refusal), 2 a wrong
   invocation.

   Since Story 23.8a the run also takes `--from-sha`, where the handover's range starts, and the target
   branch must be a new `handover/<uuid>`: between its fetch and its push the run lists every path the range
   changed, checks `.github/workflows` with `git diff --quiet`, and posts both to
   `POST /github/actions/report` with a fresh ID token and the same correlation. A workflow change ends the
   run before the push. The list never reaches a file of a platform repository and never reaches a log.

   **Re-publish `deploy/runner/s6-copy.yml` on the runner before the first handover of a Code Job.** Only its
   new blob is accepted (`vibefix.github.exchange.accepted-blobs`), and the file it replaces declares no
   `from_sha`, so nothing can be dispatched against it. Until it is re-published, the runner check reports
   drift and the 10-minute sweep alerts `github.platform_drift`.

Spike S6's probe still serves its own exchange on 8099 for its parts b and c: it answers the published
workflows' new path, `/github/actions/exchange`, too.

## The Source App on the dev stack (Story 23.5)

Every read of a Source Repository goes through the Source App, the third GitHub App (AD-10): registration's
checks (CUS-3), and the Source checks before every Job's Setup (an Assessment Job's too, since Story 23.11a) and
before the Final Merge. Each Customer
installs it on exactly their Source Repository, public or private, and adds the published
`deploy/customer/vibefix.yml` as `.github/workflows/vibefix.yml` on the default branch. vibefix binds the pair
(installation, repository) in `product.source_app_binding` when "Kiểm tra" finds the installation through
`GET /repos/{owner}/{repo}/installation`, mints every token from that installation narrowed to the one
repository, and revokes it after use.

1. **Settings of the dev Source App** (the App Spike S6 left, "Spike S6" below, step 4). On its settings page:
   - Repository permissions **Contents: Read**, **Metadata: Read**, **Actions: Read and write**, and nothing
     else; no organization or account permission. Its events are **Workflow run** (Story 24.5a), **Push** and
     **Repository** (Story 24.6). GitHub sends Installation and Installation repositories events to every App
     without a tick, so the configuration check accepts them listed or not.
   - **Webhook: on**, with its own secret, at `<tunnel>/webhooks` (Story 24.5a): "Webhooks in dev" below gives the
     steps. The daily configuration check compares its webhook as it compares the Platform App's, and the
     redelivery job reads its failed deliveries with its own JWT.
   - **Setup URL** `http://localhost:5173/api/v1/github/source-app/setup`, with **"Redirect on update"**
     ticked, so GitHub sends the Customer back to CUS-3 after an install, a change of the selection, or an
     organization's request.
   - "Where can this GitHub App be installed?": **Any account**.
2. **Give the backend its ID and key.** Put the App ID in `deploy/.env` as `VIBEFIX_SOURCE_APP_ID`; its key is
   `deploy/secrets/github-source-app-key.pem` (from Spike S6). `compose.integrations.yaml` passes both, with no
   installation ID: each Customer has their own. Recreate the backend:
   ```
   docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml up -d --build --wait backend
   ```
   Without them, registration and the Source checks answer `GITHUB_UNAVAILABLE`.
3. **Run it once.** As a Customer on CUS-3, paste a test repository you administer, tap "Cài ứng dụng của nền tảng
   trên GitHub", choose "Only select repositories" and only that repository, and come back: the wizard runs
   "Kiểm tra" and binds it. On step 3, "Thêm file workflow" opens GitHub's new-file page with
   `.github/workflows/vibefix.yml` prefilled; commit it on the default branch, come back, and tap "Kiểm tra":
   "Đúng bản nền tảng công bố". Then register. Checks to try on the way: select all repositories
   (`SOURCE_APP_WRONG_REPOSITORY`), uninstall (`SOURCE_APP_MISSING`), or edit the file
   (`WORKFLOW_MISMATCH`). An organization repository whose owner must approve the install comes back with
   "Chờ chủ tổ chức duyệt"; the next "Kiểm tra" binds it once approved.
4. **The published file changed in this story.** Story 23.5 split `vibefix.yml` into the jobs `copy`,
   `final-merge` and `scan` (each with only its permissions, and `copy` and `final-merge` refuse a run no GitHub
   App started), so its blob changed and the old one is no longer accepted. Replace the copy in `s6-source`
   (and any other test repository) with the new file before a Customer's run uses the exchange.

   **Re-publish `deploy/customer/vibefix.yml` in every test Source Repository before the first Assessment
   Job.** Story 23.11a let the `copy` job take an empty `working` input and push to the Intermediary alone,
   which an Assessment Job's one read-only copy needs; only that version is listed with `one-repository` in
   `vibefix.github.exchange.accepted-blobs`. Every earlier version stays accepted until its end date, so a
   Code Job still runs on it, but an Assessment Job of that Product blocks with `WORKFLOW_TOO_OLD` and the
   step tracker offers the Customer the published file to add again. Add it on GitHub from the tracker, or
   from CUS-4's "Kiểm tra lại" card, then start the Setup again with "Thử lại".
5. **Deleting a Product** ends its binding. vibefix never uninstalls the Customer's App: CUS-4 and CUS-2 tell
   them to deselect the repository on GitHub, or to uninstall the App when no other Product uses it.

## Webhooks in dev (Story 24.5a)

The J7 copy, the handover copy and the Final Merge no longer read their GitHub Actions run every few seconds. Each
waits for the run's `workflow_run` `completed` delivery from the App that dispatched it: the Source App for the J7
copy and the Final Merge, the Platform App for the runner's handover copy. The handover copy's path report and the
exchange's refusal of a run wake the copy too. Each run also has one `repo.actions_run_timeout` Deadline, 15 minutes
after its dispatch: the copy then reads the run once, so a completed run whose delivery never came still resolves,
and an unfinished one takes the timeout path (closed, cancelled, `RUN_FAILED`).

**Until these steps are done, every run resolves only at that Deadline, about 15 minutes after its dispatch**
(except a run the exchange refuses, whose operation wakes at once, and a handover copy whose report names a
workflow change, which ends at once). The code came first, with the
author's approval of 2026-11-21. Both Apps deliver to the same tunnel as the Actions exchange ("Actions exchange on
the dev stack" above): the backend serves `POST /webhooks` on port 8098 too, and answers 404 to anything else there.

1. **Create both secret files**, one random value each and no trailing newline, in Git Bash from the repository
   root:
   ```sh
   for app in platform source; do
     od -An -N32 -tx1 /dev/urandom | tr -d ' \n' > "deploy/secrets/github-$app-app-webhook-secret"
   done
   ```
   `deploy/secrets/` is ignored by git; never commit them. Each App gets its own: a delivery signed with the other
   App's secret is refused 401.
2. **Start the tunnel** in its own window, and keep it running:
   ```
   cloudflared tunnel --no-autoupdate --url http://localhost:8098
   ```
   Put the `https://<words>.trycloudflare.com` it prints in `deploy/.env` as `VIBEFIX_GITHUB_EXCHANGE_PUBLIC_URL`
   (no path), as for the exchange. The URL changes on every start: repeat steps 3 and 4 each time.
3. **On each App** (Developer settings › GitHub Apps › the dev Platform App, then the dev Source App):
   - General › Webhook: tick **Active**, set the **Webhook URL** to `<tunnel>/webhooks`, and paste the App's own
     secret file's content as the **Webhook secret** (`cat deploy/secrets/github-platform-app-webhook-secret` for
     the Platform App, `...-source-app-...` for the Source App). Leave SSL verification on.
   - Permissions & events › Subscribe to events: tick **Workflow run**. The Platform App keeps its other events
     (Pull request, Repository, Member, Membership, Organization); the Source App also ticks **Push** and
     **Repository** ("Source drift by webhook" below, Story 24.6). Save. Its installations need not accept anything:
     no permission changes.
4. **Recreate the backend with the overlay** (PowerShell, in `D:\KLTN\vibefix`):
   ```
   docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml -f deploy/compose.webhooks.yaml up -d --build --wait backend
   ```
   `compose.webhooks.yaml` passes both secret files; without it the stack starts as before and every delivery is
   refused 401. `vibefix.github.webhook-url` stays unset on the dev stack, since the tunnel's URL changes.
5. **Read the configuration check.** It runs daily at 04:10 Vietnam time and alerts every Administrator with
   `github.app_configuration_drift` for a difference. To read it at once, run the `vibefix-dev` suite, which compares
   both registrations with AD-10 (`VIBEFIX_DEV_*_APP_ID` and `..._KEY_FILE` set as in "Spike S4" and "The Source
   App"):
   ```
   cd backend; ./mvnw -B test -Pvibefix-dev
   ```
   It fails until both Apps send Workflow run, and the Source App Push and Repository too. Then dispatch a copy (a
   Job's Setup, or `runner-dispatch` above): the backend logs `Run … of correlation … completed, as the … App
   delivered it` within seconds of the run's end, and each App's settings page › Advanced lists the delivery with a
   202.

## Source drift by webhook (Story 24.6)

No daily poll reads the Source Repositories any more, and nothing reads them on an interval. A Code Job's Source
Repository is warned of from the Source App's own deliveries, within seconds, to the Customer and the Mentor, from
the Customer's confirmation of the head (the copy pins it) until the Job ends: Starting, Active or Closing, J7 or not.
An Assessment Job is never warned.

- A **Push** to the branch the copy is made from (the default branch the Setup read, even if the default branch is
  switched later) adds its commits to the Job's one "new commits" warning, from the delivery alone: the first push
  after the confirmation raises it and tells the Customer and the Mentor once; every later push adds to the same
  warning's list (newest last, at most 250), with no new notice, and its date stays the first push's. A push that
  lists no commit (a reset or a forced push) counts its `after`. A push whose `after` is the confirmed commit, or that
  GitHub dates at or before the head read the Customer confirmed (a late delivery), adds nothing, but the Job is still
  read. A push to another branch, and one that deletes a branch, do nothing. A later confirmation (the head moved
  before the copy) removes the warning, since the head it confirms holds those commits.
- That push, a **Repository** deleted, archived, renamed, transferred or unarchived, an **Installation** deleted,
  suspended, created, unsuspended or with new permissions accepted, an **Installation repositories** removal or
  addition, and an **Installation target** rename (the owner renamed) each queue one `repo.source_drift_read` per
  Job (GitHub-short lane). A Repository delivery is matched by the repository's ID; the installation ones by the
  installation, or by a repository they list, so a reinstalled App still finds its Products. The read goes through
  the Source App: `GONE`, `APP_UNINSTALLED`, `WORKFLOW_CHANGED`, `ARCHIVED`, `RENAMED` or `TRANSFERRED`, each once,
  and the Product's status, which opens or closes its to-do, so a fix on GitHub is recorded within seconds too. A
  GitHub failure is retried under the default policy, then waits in the Administrators' failed queue. Made private
  and edited are no drift, and do nothing.

**The author's step, after this story is merged:** on the dev Source App, Permissions & events › Subscribe to
events, tick **Push** and **Repository** beside Workflow run, and save. No permission changes, so no installation
needs to accept anything. The code came first: ticked before it, the configuration check would alert on events
AD-10 did not name yet. Until they are ticked, the check alerts `github.app_configuration_drift` daily
(`events: [workflow_run] instead of [push, repository, workflow_run]`), and nothing warns of a Source drift except
the Installation, Installation repositories and Installation target events GitHub sends every App anyway. To try it,
push a commit to a running Job's Source Repository, then reload the Job page: it shows "Dự án gốc vừa thay đổi"
(an open page only refetches the warning every minute), and the Source App's settings page › Advanced lists the
`push` delivery with a 202.

## Spike S2: VNPay sandbox refunds and transaction queries

Story 4.5 asks what the dev VNPay sandbox merchant answers: whether full and partial refunds are
enabled, whether `querydr` answers, and the exact response codes of the return (which carries the
IPN's fields), `querydr`, and refunds, including what `04` and `94` mean in practice (S2, SG-24).
Only the author can run it, with the merchant VNPay gives them. vibefix only ever calls
`sandbox.vnpayment.vn` and refuses to start with any other VNPay URL (AD-14).

1. **Register the sandbox merchant** on VNPay's sandbox registration page. VNPay emails a terminal
   code (`vnp_TmnCode`) and a hash secret. Save the hash secret, and nothing else, as
   `deploy/secrets/vnpay-hash-secret` (the folder is ignored by git). The terminal code goes on the
   command line.
2. **Create a payment.** The amount is whole VND (at least 5.000 ₫).

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/vnpay-hash-secret:/run/secrets/vnpay-hash-secret:ro backend --vibefix.cli.command=spike-s2 --vibefix.payment.vnpay.tmn-code=<terminal code> --vibefix.payment.vnpay.hash-secret-file=/run/secrets/vnpay-hash-secret --vibefix.payment.vnpay.return-url=http://localhost:5173/thanh-toan/ket-qua --step=pay --amount=10000
   ```

   Open the printed URL, pay with the test card from VNPay's sandbox page, and keep `vnp_TxnRef` and
   `vnp_CreateDate`.
3. **Check the return.** VNPay sends the browser back to the return URL (the page itself does not
   exist yet). Copy the whole address and run the same command with
   `--step=return --query='<the address>'`. It prints `vnp_ResponseCode`, `vnp_TransactionStatus`,
   `vnp_TransactionNo`, and whether the hash verified. The IPN carries the same fields; it needs a
   public URL, so it waits for Story 4.6.
4. **Query it.** Run `--step=query --txn-ref=<vnp_TxnRef> --transaction-date=<vnp_CreateDate>`, once
   right away and once again within a few seconds, to see the duplicate-request answer.
5. **Refund it**, partly first, then the rest:
   `--step=refund --txn-ref=<ref> --transaction-date=<vnp_CreateDate> --transaction-no=<vnp_TransactionNo> --amount=3000 --type=03`,
   then `--amount=7000 --type=02`. Repeat one refund at once to see a duplicate. Make a second
   payment and refund it whole with `--type=02`.
6. **Record the outcome** in the spine's memlog: every step's `vnp_ResponseCode` and `vnp_Message`,
   whether each answer's hash verified, and what `04` and `94` meant. The decision is `VnpayRefund`
   if sandbox refunds work, otherwise `LedgerRecordedRefund` (simulated test-mode money, AD-15). Then
   tell Amelia, who records it and closes Story 4.5.

The probe prints no hash and never the secret. Exit code 0 means VNPay answered with a hash that
verified, whatever its codes; 1 means it did not answer or its hash did not verify.

## VNPay refunds

The author chose `VnpayRefund` after Spike S2 (2026-10-21, AD-15). A refund goes through VNPay's
`refund` call with the environment's sandbox merchant (`vibefix.payment.vnpay.tmn-code` and
`hash-secret-file`). VNPay refunds a payment once, so each refund carries the whole amount it
returns: type `02` for the full paid amount and `03` for less.

- **A signed `00`** confirms the refund at once. VNPay shows it as processing (`05`), and no later
  query confirms it.
- **A refusal goes to the failed queue (ADM-7).** This covers a signed refusal (`93` invalid amount,
  `94` already refunded, or any other code) and a missing merchant (`VNPAY_NOT_CONFIGURED`). Check the
  transaction on VNPay's merchant portal before retrying.
- **An unsigned answer** is no answer, and is retried with the same `vnp_RequestId`.

`vibefix.payment.refund-gateway=ledger` (`VIBEFIX_PAYMENT_REFUND_GATEWAY=ledger`) records refunds on
vibefix only, labelled "Hoàn tiền mô phỏng". The tests use it, and it is the fallback when VNPay
refunds are off.

**An order at its expiry (AD-14).** With the `vnpay` gateway, an order still open after its 15
minutes, or one a later order voided, is asked about with `querydr` before it expires
(`payment.order_reconcile`, VNPay lane, behind the refunds, six attempts, the second two minutes
after the first):

- **VNPay says it is paid**, for the order's own amount: the payment is booked as its IPN would have
  booked it. An open order is applied; a voided or expired one is refunded.
- **VNPay says it failed or was reversed, or knows no such payment (`91`)**: an open order expires
  and the Customer is told.
- **VNPay says it is not completed yet (status `01`)**, or answers `91` without a signature: asked
  again every five minutes until ten minutes after the order's expiry, without using up an attempt.
  Then the order expires, so that the Customer does not wait on, and the query goes on through its
  six attempts: a payment one of them finds is refunded, and if the last still hears the same the
  query ends with nothing in the failed queue.
- **No answer** (unreachable, unsigned, `94`, or the merchant setting missing on the backend) is
  asked again; the order stays open meanwhile.
- **The failed queue (ADM-7)** gets the query after the last attempt without an answer, or at once
  for an answer that cannot be acted on.
  - `VNPAY_UNREACHABLE`, `VNPAY_QUERY_DUPLICATE`, `VNPAY_NOT_CONFIGURED`: VNPay gave no answer.
    The order has expired. A retry asks again, and a payment it then finds is refunded.
  - `VNPAY_UNSIGNED_ANSWER`: an answer came whose signature the backend could not check, such as
    the unsigned `94` of a repeated query or a gateway's error page. The order has expired. A wrong
    hash secret or terminal code on the backend looks like this too, since VNPay's answer is then
    signed with another secret or not at all: check the merchant setting first, then retry.
  - `VNPAY_QUERY_AMOUNT` (paid, with another amount than the order's), `VNPAY_QUERY_MISMATCH`
    (an answer about another payment) and `VNPAY_QUERY_UNREADABLE` (paid, with no transaction
    number): the order has expired, nothing is booked, and a retry gets the same answer. Look the
    transaction up on VNPay's merchant portal and refund it there; the platform has no record of
    this money.
  - `VNPAY_QUERY_<code>`: VNPay refused the query itself, with a signed answer. The order has
    expired.
  - `UNEXPECTED` or `LEASE_EXPIRED`, or, when the backend stopped during the last attempt, the
    code of the attempt before it (`VNPAY_UNREACHABLE`, `VNPAY_QUERY_DUPLICATE`,
    `VNPAY_NOT_CONFIGURED`, `VNPAY_UNSIGNED_ANSWER`, or `VNPAY_PAYMENT_PENDING` for a query that
    was still hearing "not completed"): the last attempt did not decide. Read the order's status
    first. The failed queue does not show it and the order's page opens only for its Customer, so
    read it in the database ("Connecting to the database" above). The queue shows the failure's
    code, its time and a link to the Job, whose address ends in the Job's id; this lists every
    failed query with the same three, the time in Vietnam's zone as the queue shows it, and its
    order's status:
    `SELECT o.job_id, e.error_code, e.completed_at AT TIME ZONE 'Asia/Ho_Chi_Minh' AS failed_at, o.status FROM operations.external_operation e JOIN payment.payment_order o ON e.operation_key = 'payment.order_reconcile:' || o.id WHERE e.type = 'payment.order_reconcile' AND e.status = 'FAILED' ORDER BY e.completed_at;`
    An order still `OPEN` can have its payment applied by a retry; left alone, it expires two
    hours after the query was first asked for. An order an earlier attempt already expired has a
    payment found by a retry refunded.

With the `ledger` gateway VNPay's API is not in use, and an open order expires at once.

Not probed on the sandbox yet, each with one `spike-s2 --step=query`:

- What `querydr` answers for a payment page that was opened and left, and whether a `91` is
  signed. The code handles `91` signed or not, and status `01`.
- Whether `vnp_Amount` in the answer is in hundredths of a VND, as everywhere else. If it is not,
  every paid order the query finds lands in the failed queue as `VNPAY_QUERY_AMOUNT`, and nothing
  wrong is booked.
- How long the window is in which a repeated query gets `94`. Until ten minutes after the order's
  expiry the code waits five minutes between two queries of a payment that is not completed,
  taking that to be past the window. After that, and after any attempt that got no answer, the
  next query comes two minutes later, then four, and so on, also while VNPay still answers "not
  completed".

## Spike S5: Verified on LinkedIn access and retention

Story 19.5 asks what Verified on LinkedIn gives the dev LinkedIn app before Story 19.6 builds on it
(S5, AD-42, AD-22). It checks whether the Development tier is granted, and what `/identityMe` and
`/verificationReport` return. LinkedIn's terms then say how long the facts may be kept and how they
are refreshed, whether `profileUrl` is stable, and which branding is required. Only the author can run
it, with their own LinkedIn account. The probe makes one consent with `r_profile_basicinfo` and
`r_verify`. It keeps the token in memory only, and neither reads nor writes the database. It creates
no account, no verification, and no signal.

1. **Create the dev LinkedIn app** on the LinkedIn developer portal (<https://www.linkedin.com/developers/apps>,
   which asks for a LinkedIn Page to own the app):
   - Products: request **Verified on LinkedIn** at the **Development** tier. The Lite tier, and its
     review, are for the production app (AD-25).
   - Auth › Authorized redirect URLs: `http://localhost:5173/spike-s5/linkedin`
     (`vibefix.linkedin.redirect-uri`). The Vite proxy does not forward this path, so the code goes no
     further than the SPA's not-found page, and you copy it from the address bar. Story 19.6's own
     callback will live under `/link/oauth2`, which Vite forwards to the backend.
   - Auth › OAuth 2.0 scopes should then list `r_profile_basicinfo` and `r_verify`.
2. **Save the two secret files.** Copy the Client ID into `deploy/secrets/linkedin-client-id` and the
   Primary Client Secret into `deploy/secrets/linkedin-client-secret`, then `chmod 444` both (to edit
   one later, `chmod 644` it first, and `chmod 444` after). They are secret files like the others: the
   application refuses to start with `LINKEDIN_CLIENT_SECRET` as an environment variable, a JVM system
   property, or a command-line argument. `compose.yaml` does not mount them; the two commands below do,
   and `dev-secrets.sh` leaves them alone. Create both files before the first run. For a missing file,
   Docker creates an empty folder in its place, and the probe answers that the secret file is missing.
   Delete such a folder before writing the file:
   `rm -rf deploy/secrets/linkedin-client-id deploy/secrets/linkedin-client-secret`.
3. **Authorize.** The probe starts the backend image under `cli` like the other probes, so the stack's
   `postgres` must be up and its database already migrated by the stack. Rebuild the image first if the
   branch changed (`docker compose -f deploy/compose.yaml build backend`). Both commands pass
   `--spring.flyway.enabled=false`, so the probe applies no migration to your dev database. Then run:

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/linkedin-client-id:/run/secrets/linkedin-client-id:ro -v ./deploy/secrets/linkedin-client-secret:/run/secrets/linkedin-client-secret:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s5 --step=authorize
   ```

   It prints a LinkedIn authorization URL with a new `state`, and that `state`. Open the URL and sign
   in to LinkedIn as yourself. Allow the consent, and complete LinkedIn's identity verification if it
   asks. LinkedIn then sends the browser to `http://localhost:5173/spike-s5/linkedin?code=…&state=…`,
   where the SPA says the page was not found. Copy that whole address at once: the code is short-lived
   and works once.
4. **Exchange.** Run the same command with the second step, quoting the address:

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/linkedin-client-id:/run/secrets/linkedin-client-id:ro -v ./deploy/secrets/linkedin-client-secret:/run/secrets/linkedin-client-secret:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s5 --step=exchange --state=<the state step 3 printed> --query='<the address>'
   ```

   It checks the `state`, then exchanges the code with the client secret. In the same process it reads
   `identityMe` and `verificationReport` with the token, under the `LinkedIn-Version` header
   (`vibefix.linkedin.api-version`, `202609` by default). LinkedIn serves each monthly version for
   about a year. For a version it no longer serves, the reads answer `HTTP 426, refused with code=…`
   (for example `NONEXISTENT_VERSION`) and a `message=` line. The code is used up by then, so start
   again from step 3, and add a recent version to the exchange command, for example
   `--vibefix.linkedin.api-version=202610`. For each call it prints the HTTP status and the JSON shape
   of the answer:
   - **Strings are masked.** Letters become `x` or `X` and digits `9`. A URL shows the form of its
     scheme, host and path, and the names of its query parameters only. A key that is not a plain field
     name (a member ID, a URN) shows as `key(N)`.
   - **Personal fields stay masked.** Below a field that names a person (a name, a URL, an ID, a
     picture), every value stays masked, numbers included.
   - **Some values show as they are:** upper-case values such as `IDENTITY` in `status`, `code`,
     `error`, `type`, the category fields, and inside `verifications`, a lower-case `scope`, and
     `downloadUrlExpiresAt`.
   - **Tokens show as `<redacted>`,** and so does any value that holds the code, the client secret, or
     a token.
   - **It also prints** the token's `expires_in` and `refresh_token_expires_in`, and each picture's
     `downloadUrlExpiresAt` with its date and how far away it is.

   A refusal prints LinkedIn's status and error code (`error=invalid_grant`, `code=ACCESS_DENIED`).
   From HTTP 400 up, it also prints LinkedIn's `message` and `error_description`. A `state` that does
   not match makes no token request. The token, the code, and the client secret are never printed,
   logged, or written.
5. **Record the Outcome** in Story 19.5's spec, section "Outcome". Paste the printed shapes (already
   masked): the fields, the member `id`, the form of `profileUrl`, the picture URL with
   `downloadUrlExpiresAt`, and the verification categories. From LinkedIn's documentation and the
   developer portal, answer these questions:
   - Does the Lite tier need a review, and what is its status?
   - How long may the facts be kept without a refresh? This sets `valid_until` of `LINKEDIN`
     verifications (90 days until then, AD-42).
   - How must the facts be refreshed: by verifying again, or with a refresh token?
   - Is `profileUrl` stable enough to show and to record as the `LINKEDIN` signal? If not, only
     `LINKEDIN_SUB` is recorded.
   - Which branding is required: the wording, a logo or an attribution, and whether it may be combined
     with other verification marks?
   - May the badge show from stored facts, in Vietnamese, next to the other verifications?
   - May the categories appear in the bid comparison? If not, LinkedIn shows on the public profile
     only.

   Then decide with Winston (architect) and Sally (UX designer). Their owners then update the spine's
   S5 row, AD-42's validity, N-25, and UX-DR92. Story 19.6 stays blocked in sprint status until then.
   If LinkedIn refuses access, or its terms forbid keeping the facts, Story 19.6 ships its Tier 3
   fallback ("Chưa xác minh", with no action).

Exit code 0 means LinkedIn answered every call. 1 means a refusal, a `state` that does not match, no
answer within 20 seconds, or a value no HTTP header allows. 2 means a wrong invocation, or a missing
setting or secret file (with the usage). LinkedIn lists the app among your permitted services, where
you can remove its access after the spike.

## Spike S6: copies on the Customer's Actions, one runner, tokens through OIDC

Spike S6 tries the Free-plan design before the correct-course rewrites AD-10, AD-11, and FR-18 to FR-21.
Since vibefix stops scanning, the correct-course also rewrites FR-8, FR-65, AD-18, AD-32, Epic 3, and
Story 7.4. This is the revision of 2026-11-10. It replaces the first probe of 2026-11-09, which used a
runner organization, a Runner App, sealed tokens, and a scan in Actions. The first probe's question of
what a scan costs in Actions minutes is dropped with the scan. In this design:

- vibefix scans nothing;
- the Intermediary and Working Repositories are private copies, and the Customer reads only the
  Intermediary Repository;
- the J7 copy (the Customer's repository to the Intermediary and Working Repositories) and the Final
  Merge (the Intermediary Repository to a new `vibefix/…` branch of the Customer's repository) run on
  GitHub Actions in the Customer's own repository. They come from one file the Customer adds:
  `deploy/customer/vibefix.yml`, as `.github/workflows/vibefix.yml`. The Source App dispatches it;
- the handover copy (the Working Repository to a new `handover/<uuid>` branch of the Intermediary
  Repository) runs in `vibefix-dev/vibefix-runner`, the only repository of `vibefix-dev` whose Actions may
  run ("Selected repositories"). The Platform App dispatches `deploy/runner/s6-copy.yml` there, and the run
  posts the handover's changed paths back at `POST /github/actions/report`. There is no Runner App and no
  second organization;
- no workflow holds a secret. Each run asks GitHub Actions for an OIDC ID token with the audience
  `vibefix`, and exchanges it at vibefix for a Platform App token narrowed to its repositories. During
  the spike the probe serves that exchange itself, reached through a cloudflared quick tunnel;
- the same `vibefix.yml` offers the Customer an optional `scan` operation, to help with the J7
  self-confirmation that secrets and personal data are removed or revoked. The Source App may dispatch
  it, and the Customer may start it from the repository's Actions tab, with every other input empty
  (the correlation too). It runs in a job of its own, `scan`, whose permissions are `contents: read`
  and nothing else: no `id-token`, so it can get no vibefix token, and the copy job (`vibefix`, with
  `contents: write` and `id-token: write`) is skipped. The job:
  - downloads the gitleaks CLI v8.30.1 `linux_x64` tarball and checks it against the sha256 pinned in
    the file, copied from the release's official checksums file, before extracting it;
  - fetches the default branch's whole history with the run's own `GITHUB_TOKEN`, without the object
    check the copy uses, so a legacy history is still read; `git check-ref-format --branch` judges the
    branch name;
  - scans it with gitleaks' default rules plus `vnpay-hash-secret`, `momo-secret-key` and `zalopay-key`,
    ported from `backend/src/main/resources/scanning/rules.yaml` with their patterns and capture group
    and its `placeholders` filter on the value. VNPay keeps its keywords; MoMo and ZaloPay keep none,
    because gitleaks reads keywords per changed hunk, where the provider's name is often missing.
    `--redact` keeps values out, and `--ignore-gitleaks-allow` keeps `gitleaks:allow` comments from
    silencing a finding;
  - writes the run's summary: the commit scanned, and each finding's rule, file, short commit and line,
    never its value. Its log holds `::error::` lines and one count line,
    `VIBEFIX_SCAN head=<sha> findings=<n>`, and no output of git or gitleaks: a failed scan's reason
    (git's or gitleaks' last lines) goes to the summary. The run fails when n > 0, and when the scan
    itself fails, which prints no count line.

  The scan gates nothing: the Customer still confirms at J7 by themselves, and vibefix handles only the
  head and n, never a finding's file, rule or value. n is the Customer's own run's report, not evidence
  the platform checked: the Customer's repository and its Actions are theirs.

The probe `spike-s6` runs in three parts. Only the author can run it, on GitHub, as an owner of
`vibefix-dev` and with a second account as the Customer.

- **The exchange.** `POST /exchange` on `--exchange-port` (8099 by default) takes `{id_token,
  correlation}`. The probe registers each correlation just before it dispatches the run, and issues one
  token per correlation only when all of these hold:
  - the ID token's RS256 signature verifies against GitHub's key set
    (`https://token.actions.githubusercontent.com/.well-known/jwks`);
  - its issuer is GitHub's, `aud` is exactly `vibefix`, and `exp`, `nbf` and `iat` are valid within 60
    seconds;
  - `repository` and `repository_id` are the correlation's repository, `event_name` is
    `workflow_dispatch`, and `runner_environment` is `github-hosted`;
  - the run read back with the repository's own App has the expected workflow file's `path`, a
    `head_sha` equal to the claim `workflow_sha`, the dispatching App's bot as `triggering_actor`, and the
    correlation in its `display_title`;
  - the workflow file's blob at `workflow_sha` equals `git hash-object` of the published file (CRLF read
    as LF);
  - last, `ref` is that repository's default branch. The blob comes first, so a changed file on another
    branch is refused as `blob`, and the published file on another branch as `ref`.

  Anything else is answered 403 with one reason code, for example `signature`, `blob`, `ref`, `actor`, or
  `replay`, and the run fails without a token. A refusal after the signature, issuer, audience and times
  are verified is kept on its correlation and printed; one before that names no correlation for sure,
  so the probe counts it only. The probe never prints the ID token or the token. A token is revoked when
  its run ends, or when the probe exits, Ctrl+C and `docker stop` included.
- **What each run gets.** The J7 copy: the Intermediary and Working Repositories, contents and workflows
  write. A handover: the Working and Intermediary Repositories, contents and workflows write. The Final
  Merge: the Intermediary Repository, contents read; it pushes the new branch with its own
  `GITHUB_TOKEN`.
- **Tokens.** Every token the probe mints itself is for one check or one run, and revoked after it. The
  probe reads GitHub's answer to each revocation: "token not revoked: HTTP n" fails the run. Tokens are
  narrowed by numeric repository IDs, except those nothing can narrow, as in Spike S4: a repository's
  lookup by name for its ID, the creation of the two repositories, the organization reads, and the
  installations' repository listings.
- **What the probe deletes.** Only the runner's run logs, after it has printed the last 40 lines of a
  failed step to stderr. A Customer's run logs stay in the Customer's repository. A scan run's logs are
  only searched for the count line: no line of them is printed, even when the run fails.
- **What stays on GitHub.** The repositories, branches, and pull requests the probe creates; the
  runner's workflow file; the runs themselves, whose inputs (repository names, branches, SHAs, the
  exchange's address) anyone who can read that repository can read. No input carries a token.

1. **Configure `vibefix-dev`** as an owner. Part b's first check reads each setting back.
   - Settings › Authentication security: require two-factor authentication.
   - Settings › Member privileges: set the base permission to "No permission", and untick private
     repositories under "Repository forking".
   - Settings › Actions › General › Policies: "Selected repositories", with only `vibefix-runner` listed
     (step 2), and "Allow vibefix-dev actions and reusable workflows" (`allowed_actions=local_only`): the
     workflows use none. Under "Workflow permissions", keep "Read repository contents and packages
     permissions", and leave "Allow GitHub Actions to create and approve pull requests" unticked.
   - Set `VIBEFIX_GITHUB_RUNNER_REPOSITORY=vibefix-runner` in `deploy/.env`, and restart the stack with
     both files (`docker compose -f deploy/compose.yaml -f deploy/compose.integrations.yaml up -d --build
     --wait`): `compose.yaml` alone recreates the backend without the Platform App, Source App and VNPay. With
     it, the dev stack's Job setup and platform guard expect exactly these Actions settings, and the
     daily check expects the Platform App to hold Actions write. Without it, they report both as
     differences. The probe's commands below read it from `deploy/.env` too, as the stack does.
2. **Create the runner.** In `vibefix-dev`, create the private repository `vibefix-runner` and tick "Add
   a README" so that `main` exists. Leave it otherwise empty: part b writes `.github/workflows/s6-copy.yml`
   there and refuses a runner with any other workflow, a default branch other than `main`, or one that
   is public.
3. **Give the Platform App Actions write.** Developer settings › GitHub Apps › the dev Platform App ›
   Permissions › Repository permissions › Actions: "Read and write". Then accept the changed permissions
   on its installation on `vibefix-dev` (Settings › GitHub Apps › Configure). Part b compares the
   registration with AD-10's permissions plus `actions=write`, and fails with "installation has not
   accepted actions write" until the installation accepted it.
4. **The Source App.** A public App ("Any account"), with the webhook off for this spike (Story 24.5a turned it on
   for the stack: "Webhooks in dev" above):
   - repository permissions: Contents **read**, Metadata **read**, and Actions **read and write**,
     nothing else;
   - no organization permission, no event (since Stories 24.5a and 24.6 the stack's Source App subscribes to
     Workflow run, Push and Repository; the probe accepts those, and no event beyond them).

   Save its key as `deploy/secrets/github-source-app-key.pem`, and note the App ID. An App kept from the
   first probe needs Actions added; the Customer then accepts the changed permissions, or part b's check
   3 fails with "installation has not accepted actions write".
5. **As the Customer** (your second account, outside `vibefix-dev`, with two-factor authentication on):
   - create a private repository with a few commits;
   - add `deploy/customer/vibefix.yml` unchanged as `.github/workflows/vibefix.yml` on its default branch;
   - install the Source App on that repository only;
   - for the tampered check, create a branch, for example `tampered`, whose `vibefix.yml` differs by one
     added comment line;
   - for the scan (`--scan`, optional), nothing yet: part b runs with `--scan` once before and once
     after a made-up VNPay value is committed (step 8).
6. **Open the tunnel.** Install cloudflared (`winget install --id Cloudflare.cloudflared`) and run, in a
   terminal of its own:

   ```sh
   cloudflared tunnel --no-autoupdate --url http://localhost:8099
   ```

   It prints an address such as `https://<words>.trycloudflare.com`: that is `--exchange-url`, without a
   path. Keep it running through parts b and c. A quick tunnel gets a new address each time it starts,
   and nobody else can use the exchange: it issues a token only for a run the probe has just dispatched.
   Cloudflare ends TLS at its edge, so each ID token and each token issued passes through Cloudflare in
   clear. Both are short-lived: an ID token lasts minutes, and an issued token is narrowed to the spike's
   repositories and revoked when its run ends. A released design would end TLS at vibefix's own host.
7. **Run part a: the Source App.** The probe starts the backend image under `cli`, like the other probes.
   Run the probe commands from PowerShell, not Git Bash: Git Bash rewrites the arguments that start with
   `/` (`/run/secrets/...` becomes `C:/Program Files/Git/run/secrets/...`, and a `-v` mount gains `;`), so
   the probe finds no key; in Git Bash, prefix the command with `MSYS_NO_PATHCONV=1`. PowerShell 5.1 passes
   them unchanged, `dev,cli` included (2026-11-11).
   So the stack's `postgres` must be up, with its database already migrated by the stack, and
   `--spring.flyway.enabled=false` keeps the probe from migrating your dev database.

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-source-app-key.pem:/run/secrets/github-source-app-key:ro -v ./deploy/customer/vibefix.yml:/run/customer/vibefix.yml:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s6 --part=a --source=<Customer>/<private repository> --customer=<Customer> --source-app-id=<Source App ID> --source-app-key-file=/run/secrets/github-source-app-key --customer-workflow=/run/customer/vibefix.yml
   ```

   It checks the registration (Contents and Metadata read, Actions write, no event outside AD-10's), the
   installation and
   its selection (only `--source`), a Contents-read token narrowed to the source (`private=true`, the
   default branch and its head), the Customer's `admin` permission (AD-13), a ref creation, which must be
   refused, and the blob of the Customer's `vibefix.yml` against the published file.
8. **Run part b: the J7 copy on the Customer's Actions.** It needs the dev Platform App as for Spike S4,
   the exchange port published on `127.0.0.1`, and the files above, each mounted read-only.

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -p 127.0.0.1:8099:8099 -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro -v ./deploy/secrets/github-source-app-key.pem:/run/secrets/github-source-app-key:ro -v ./deploy/customer/vibefix.yml:/run/customer/vibefix.yml:ro -v ./deploy/runner:/run/runner:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s6 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --part=b --source=<Customer>/<private repository> --source-app-id=<Source App ID> --source-app-key-file=/run/secrets/github-source-app-key --customer-workflow=/run/customer/vibefix.yml --workflows-dir=/run/runner --exchange-url=https://<words>.trycloudflare.com --tampered-ref=tampered
   ```

   - **The checks before anything is created.** `vibefix-dev`'s settings with the runner (step 1),
     including `members_can_fork_private_repositories`. The Platform App's registration and what its
     installation accepted, and the runner: private, on `main`, Actions enabled, and its
     `.github/workflows/` holding nothing but `s6-copy.yml`, read before the probe writes that file with
     a Platform token narrowed to it. The Source App's registration and installation (with Actions write
     accepted), the source's head, and the Customer's `vibefix.yml` blob.
   - **Only then** does it create `s6-{yyyyMMddHHmm}-intermediary` and `-working` (`--prefix`, letters,
     digits, and hyphens, names them otherwise): private, with `allow_forking=false`, and their features
     off.
   - **The J7 copy.** The Source App dispatches `vibefix.yml` with `operation=copy` on the default branch.
     The run exchanges its ID token and pushes the source's head to both repositories, which the probe
     reads back at that commit. Check 7 prints the run as the probe reads it (path, event, triggering
     actor, head) and what the exchange issued: one token for that run, requested for the two
     repositories, revoked HTTP 204.
   - **The other checks.** Actions read as disabled on both new repositories, and what Free answers to a
     ruleset on the private Intermediary (an answer that names no plan fails). With `--tampered-ref`, the
     same dispatch on that branch must be refused a token, with both repositories read back unchanged
     (a head that cannot be read fails the check). Its changed file is refused as `blob`; `ref` passes
     too, for a branch whose file is the published one. Without `--tampered-ref`, the check is skipped.
     Check 11 gives the duration and billed minutes of every copy run, and their totals.
   - **The gitleaks scan (check 12, "gitleaks on Customer's Actions"), with `--scan`** added to the
     command above (a flag, part b only).
     - **When.** After check 3 passed, whatever checks 1 and 2 answered: the scan creates nothing. The
       Source App dispatches `vibefix.yml` with `operation=scan` and a correlation on the default branch,
       with no other input, and the probe waits as for the other runs. The exchange expects nothing for
       it.
     - **What it reads.** The run as the Customer's file: its `path` must be
       `.github/workflows/vibefix.yml`, and the file's blob at its `head_sha` the published file's, as
       check 3 and the exchange compare it. Then the run's logs, with a Source App token narrowed to the
       source (Actions read), for the one `VIBEFIX_SCAN head=<sha> findings=<n>` line: it must start
       with GitHub's timestamp, appear at most once in each file of the logs, and agree across them. A
       log with no such line is read once more after a poll, since GitHub may still be writing it.
     - **What it prints.** The conclusion, n, the head scanned, the run's `path`, `head_sha` and blob,
       the duration and the billed minutes, and the failed step for a run that did not succeed.
     - **OK** when the run is the published file's, the line is there once with a 40-hex head, and the
       conclusion matches n: success at 0, failure above 0 (a Customer whose history holds a finding sees
       a failed run, and the check still passes). It fails otherwise, for example when the gitleaks
       download does not match its sha256 or the scan itself fails. Without `--scan`, check 12 is skipped
       and nothing is dispatched.
     - **Time and minutes.** The scan shares the job's 15-minute limit and the probe's 20-minute wait.
       It bills the Customer's minutes, which are free on a public repository. It is not in check 11's
       totals: check 12 prints its own duration and billed minutes.
     - **Twice.** Run part b with `--scan` once as the repository is, and record check 12's line
       (`findings=0` on a clean history, conclusion success). Then, as the Customer, commit on the default
       branch a made-up VNPay value, a line `vnp_HashSecret=` followed by 20 letters and digits of your
       own (not a placeholder such as `xxxx…` or `0000…`), and remove it in a later commit: the scan
       reads the whole history, so it still finds it. Run part b with `--scan` again, with a new
       `--prefix`, and record check 12's line once more (`findings=1` or more, conclusion failure, the
       check OK).
   - **Each run** prints which field of the dispatch answer carried its run ID, or that it was found by
     its `run-name` after a 204. A dispatch answered 404 is tried again up to 6 times. A run is polled
     every 10 seconds for up to 20 minutes (the job stops itself at 15); one not completed then is
     cancelled, its token revoked, and its logs left. A billed minute comes from the run's
     `timing.billable` when GitHub gives one, else from its jobs' start and end times; each job is rounded
     up to the minute. The Customer's runs bill the Customer's minutes, and the runner's bill
     `vibefix-dev`'s.
9. **Run part c: the Customer, the handovers, and the Final Merge**, with part b's prefix.

   ```sh
   docker compose -f deploy/compose.yaml run --rm --no-deps -p 127.0.0.1:8099:8099 -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro -v ./deploy/secrets/github-source-app-key.pem:/run/secrets/github-source-app-key:ro -v ./deploy/customer/vibefix.yml:/run/customer/vibefix.yml:ro -v ./deploy/runner:/run/runner:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s6 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --part=c --prefix=<part b's prefix> --customer=<Customer> --source=<Customer>/<private repository> --source-app-id=<Source App ID> --source-app-key-file=/run/secrets/github-source-app-key --customer-workflow=/run/customer/vibefix.yml --workflows-dir=/run/runner --exchange-url=https://<words>.trycloudflare.com
   ```

   - **The first run** invites the Customer to the Intermediary Repository with `pull`, prints "accept,
     then run again", and exits 0. Accept the invitation as the Customer
     (`https://github.com/vibefix-dev/<prefix>-intermediary/invitations`).
   - **The same command again** reads `read` back on the Intermediary Repository, and `none` or 404 on the
     Working Repository. It then makes two Contents-API commits on the Working Repository's default
     branch, H1 and H2, a child of H1. The Platform App dispatches `s6-copy.yml` on the runner for each:
     the run exchanges its ID token and copies the commit to `handover/<prefix>-1` and `-2`, read back,
     with a pull request each.
   - **Then** it merges pull request 2 with `merge_method: merge` at H2, and prints pull request 1's
     `state` and `merged`; if pull request 1 is still open, it closes it with a comment and reads the
     close back.
   - **Last, the Final Merge.** The Source App dispatches `vibefix.yml` with `operation=final-merge`. The
     run reads the Intermediary Repository's merge commit with a token narrowed to it (contents read) and
     pushes it as the new branch `vibefix/final-<prefix>` with its own `GITHUB_TOKEN`. The probe reads that
     branch back with the Source App, at the merge commit.

   Part c runs once per prefix: if `handover/<prefix>-1` or `vibefix/final-<prefix>` exists, run part b
   again with a new prefix.
10. **Check by hand as the Customer**, signed in as that account:
    - the Intermediary Repository is visible, and "Download ZIP" and `git clone` both work;
    - Fork is disabled, a push is refused, and the Working Repository answers 404;
    - the Actions tab of the Customer's repository shows the `vibefix` runs, their logs show `***` where
      a token was, and the tampered run failed at "Exchange the ID token";
    - each scan run (with `--scan`) ran the `scan` job only, the `vibefix` job skipped; its summary names
      the commit scanned and lists each finding's rule, file, short commit and line with no value; its
      "Scan with gitleaks" log holds the one `VIBEFIX_SCAN head=<sha> findings=<n>` line, `::error::`
      lines, and nothing of git or gitleaks;
    - started by hand from the Actions tab (`operation` scan, every other input empty), a scan runs the
      same way;
    - `vibefix/final-<prefix>` is a branch of the Customer's repository.

    Then invite an account without two-factor authentication to the Intermediary Repository (Settings ›
    Collaborators), and check that it cannot accept the invitation.
11. **Record the Outcome** in the revision's spec (`spec-s6r-spike-customer-actions-oidc.md`):
    - each part's lines, and the field that carried the run ID;
    - the tampered run's reason code, and Free's answer to the ruleset;
    - pull request 1's state after pull request 2 merged;
    - the duration and billed minutes of each run, and whose minutes they were;
    - with `--scan`, both check-12 lines, before and after the made-up VNPay value: the conclusion, n,
      the head, the duration and the billed minutes;
    - the manual checks.

    The correct-course then rewrites AD-10, AD-11, and FR-18 to FR-21 from it, and, with scanning
    dropped, FR-8, FR-65, AD-18, AD-32, Epic 3, and Story 7.4.
12. **Tear down** by hand once the Outcome is recorded. The probe deletes none of this:
    - in `vibefix-dev`, the `s6-…-intermediary` and `s6-…-working` repositories, and every run under the
      runner's Actions;
    - in the Customer's repository, the `vibefix/final-…` and `tampered` branches, the `vibefix` runs, and
      `.github/workflows/vibefix.yml`, and the Customer's installation of the Source App (the Customer's
      Settings › Applications); a made-up key committed for the scan stays in that history, so delete
      the repository itself if it was made for the spike;
    - any `s6-refused-…` branch that part a's ref check reported ACCEPTED on the Customer's repository;
    - the Source App (Developer settings › GitHub Apps › Advanced › Delete) and its key,
      `deploy/secrets/github-source-app-key.pem`;
    - not the runner: since Story 23.3 the platform requires it, so Actions write on the Platform App,
      `VIBEFIX_GITHUB_RUNNER_REPOSITORY` in `deploy/.env`, the `vibefix-runner` repository, and the Actions
      policy "Selected repositories" listing it alone all stay (see "Code Job setup on the dev stack");
    - from the first probe of 2026-11-09, if they still exist: the runner organization
      `vibefix-runner-dev` with its Runner App and `github-runner-app-key.pem`, the Actions secret
      `VIBEFIX_RUNNER_KEY`, and the key pairs `runner-key.pem`, `runner-key.pub.pem`, and
      `runner-result-key.pem` in `deploy/secrets/`.

Exit code 0 means every check passed or was skipped, or part c is waiting for the invitation. 1 means a
check failed, a token was not revoked, the stack is not `dev` (whatever the arguments), the runner is not
configured for parts b and c, or the exchange port cannot be bound. 2 means a wrong invocation (with the
usage), or a file that cannot be read: a key file that holds no usable key, the published
`vibefix.yml`, or `s6-copy.yml` in `--workflows-dir` (the probe names the file's role, never what it
holds).

## Spike S7: a start from a platform commit, a Final Merge into an unrelated repository, a download with no account

Spike S7 settles three GitHub behaviours that the job-first change of 2026-12-02 rests on (R87, R96, R97), so
that Stories 26.7 and 26.8 can be specified. Each has a fallback in the proposal's section 4.3. The probe
`spike-s7` is `spike-s6`'s own class and answers to a second command name; it reuses S6's checks (the
organization's settings, the Platform App and the runner, the private repositories, the handover copy on the
runner through the exchange, the pull request, the merge, the Final Merge on the Customer's Actions) and adds
what S7 asks. It changes neither `deploy/customer/vibefix.yml` nor `deploy/runner/s6-copy.yml`: the spike must
show whether the published files work as they are. Only the author can run it, on GitHub, against
`vibefix-dev`, on the dev stack (any other stack is refused before an argument is read).

Setup is S6's, steps 1 to 6 above: `vibefix-dev` configured, the runner with Actions enabled, the Platform App
holding Actions write, the Source App, a private repository of the Customer's with `vibefix.yml` unchanged, and
the cloudflared tunnel. The Customer is not invited to anything in S7.

The commands run from PowerShell, as in S6 (step 7). The prefix names the two repositories,
`<prefix>-intermediary` and `<prefix>-working` (letters, digits, and hyphens; `s7-<UTC yyyyMMddHHmm>` unless
`--prefix` is given). Parts b and c take part a's prefix.

- **Part a: one start for both repositories, then the first handover (R87).**

  ```sh
  docker compose -f deploy/compose.yaml run --rm --no-deps -p 127.0.0.1:8099:8099 -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro -v ./deploy/runner:/run/runner:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s7 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --part=a --workflows-dir=/run/runner --exchange-url=https://<words>.trycloudflare.com [--prefix=<name>] [--fallback]
  ```

  Checks 1 to 4 are S6's: the organization's settings, the Platform App and the runner, and the two new private
  repositories (nothing is created unless the first two pass). Then:
  - **5 and 6, the platform commit.** `README.md`, with a line naming the Job (the prefix), is each
    repository's first commit, made with the contents endpoint (the Git database endpoints answer 409 on an
    empty repository) with the same content, message, author, committer and dates in both. The date asked is
    the run's clock minus one day, so that GitHub's own stamp cannot pass for it. The dates GitHub answers are
    printed beside the one asked, with `commit.verification.verified` and `reason`.
  - **7, one commit.** Both heads are read back. "One commit, by the contents endpoint", the result Story 26.7
    wants, needs equal heads and both answers' `author.date` and `committer.date` equal to the date asked.
    Equal heads with dates GitHub changed fail the check (they agree by coincidence). Different heads: the
    probe names the cause from what GitHub answered (changed dates, a signed commit, or not known), makes the
    Intermediary's commit in the Working Repository with the Git database endpoints (same tree, message,
    author, committer and dates, no parent; with the Intermediary's `verification.signature` when it is
    signed, which the endpoint accepts, so that the copy can be the same object) and moves the Working
    Repository's default branch to it by force, the one forced move of S7, on a repository created seconds
    before with nobody invited. It reports which way gave one commit. Neither way working fails the check,
    says which of the two the second was, and R87's fallback applies. A signature and its payload are never
    printed.
  - **8 to 10, the first handover.** One commit on the Working Repository as the team's push (a file stands in
    for the Customer's code), the handover copy to `handover/<uuid>` on the runner through the exchange, the
    pull request opened by the Platform App, and the merge with `merge_method: merge` and the pinned `sha`,
    read back as merged. A pull request GitHub refuses ("no history in common") fails check 9 with GitHub's
    message, which is also R87's fallback.
  - **11 and 12.** Actions read as disabled on both repositories, then every run's duration and billed minutes.
  - **`--fallback`.** What Story 26.7 builds if no way gives one commit: both repositories stay empty (checks 5
    to 7 are skipped), and
    - **8** the Customer's code as the Working Repository's first commit (B, a root commit) and the team's first
      push H1 on top of it. `s6-copy.yml` as published needs a `from_sha` that is a commit and a strict
      ancestor of the commit copied (its inputs, and the fetch step's `merge-base --is-ancestor`), which a root
      Handover Commit has none of, so the range starts at B;
    - **9** H1 is copied to `handover/<uuid>`, which becomes the Intermediary's first content. The asserted
      datum is the Intermediary's default branch read back after that push, printed: it must be
      `handover/<uuid>` (the first branch pushed), and `main` while absent fails the check. The probe also
      asks for a pull request, which GitHub must refuse (its text is printed); a pull request that opens is a
      FAIL, since the fallback would not be needed;
    - **10** `main` is created at H1 (the first branch pushed to an empty repository is its default branch, so
      the default branch was `handover/<uuid>`), made the default branch with `PATCH /repos/{owner}/{repo}`,
      and both are read back;
    - **11 to 13** a second commit H2, its copy, its pull request against `main`, and its merge; **14 and 15**
      are checks 11 and 12 above.

    Run it only if the main way fails, or once to know the fallback works.
  - **Refused (exit 2).** A prefix whose `<prefix>-intermediary` or `-working` exists, before anything is
    written.

- **Part b: the Final Merge into a repository that shares no history (R96).**

  ```sh
  docker compose -f deploy/compose.yaml run --rm --no-deps -p 127.0.0.1:8099:8099 -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro -v ./deploy/secrets/github-source-app-key.pem:/run/secrets/github-source-app-key:ro -v ./deploy/customer/vibefix.yml:/run/customer/vibefix.yml:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s7 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --part=b --prefix=<part a's prefix> --source=<Customer>/<private repository> --source-app-id=<Source App ID> --source-app-key-file=/run/secrets/github-source-app-key --customer-workflow=/run/customer/vibefix.yml --exchange-url=https://<words>.trycloudflare.com
  ```

  `--source` is a repository of the author's that the Source App is installed on (only on it), whose default
  branch holds the published `vibefix.yml`, and that has nothing in common with the Intermediary. Run it
  twice, with a new part a prefix each time: on a repository with content of its own, and on a new repository
  that holds only the workflow file. The checks:
  1. the Source App, its installation, its Actions write accepted, and the published file's blob, as S6's part
     b check 3;
  2. a `vibefix/final-<prefix>` already on the source is refused first (exit 2, naming the branch: an earlier
     run of part b on the same prefix pushed it, and it holds the Intermediary's head). Then the
     Intermediary's head commit must not be in the source (`GET .../git/commits/{sha}` with a Source App
     token narrowed to it). A source that holds it is refused (exit 2): its history is related;
  3. the Final Merge on the Customer's Actions: the Source App dispatches `vibefix.yml` with
     `operation=final-merge` for `vibefix/final-<prefix>`, and the probe reads the branch back with the Source
     App at the Intermediary's default-branch head, which is printed with its parent count (a merge has
     two). A failed run prints its failed step, as in S6;
  4. GitHub's compare answer for the source's default branch and that branch, printed as GitHub gives it (an
     unrelated history is documented to answer 404); the author also opens the branch on GitHub as the
     Customer would and notes what is shown;
  5. every run's duration and billed minutes.

  The published `vibefix.yml` refuses a Final Merge whose range touches `.github/workflows/`, and with an
  unrelated history that range is the Intermediary's whole history, so a Job whose history holds a workflow
  file anywhere is refused. Try that case by hand only if the first two runs pass.

- **Part c: the archive address with no GitHub account (R97).**

  ```sh
  docker compose -f deploy/compose.yaml run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,cli -v ./deploy/secrets/github-platform-app-key.pem:/run/secrets/github-platform-app-key:ro backend --spring.flyway.enabled=false --vibefix.cli.command=spike-s7 --vibefix.github.platform-app.id=<App ID> --vibefix.github.platform-app.installation-id=<installation ID> --vibefix.github.platform-app.key-file=/run/secrets/github-platform-app-key --part=c --prefix=<part a's prefix> [--print-address] [--wait-expiry]
  ```

  It needs no exchange, no Source App and no runner. For the Intermediary's default-branch head:
  1. a Platform token narrowed to that repository with `contents: read` asks GitHub for the zip archive
     (`GET /repos/{owner}/{repo}/zipball/{sha}`); the redirect is not followed, and its `Location` is the
     address (temporary for a private repository: GitHub documents five minutes). The token is kept alive;
  2. the address is fetched with no `Authorization` header and no cookie, while that token is still alive:
     its status, content type, the file name GitHub proposes, the size, and whether the bytes begin as a zip
     file. 200 and a zip file passes; any other status, or a page in place of the file, fails with the status
     and content type, and says GitHub does not serve the zip file to a browser with no session;
  3. the token is revoked and GitHub's answer read (204). It is revoked on every path, also when an earlier
     check failed;
  4. the address is fetched again with no credential, after the revocation. Served passes. Not served after
     check 2 served it fails with "the address stopped working when its token was revoked: the platform must
     keep that token until the download ends", a finding for Story 26.8 and no question of a session. Not
     served either time fails with that fetch's status;
  5. with `--wait-expiry`, the probe waits six minutes and fetches the address again, and reports whether
     GitHub still serves it. Either answer is recorded, neither is a failure; it is skipped when check 4 did
     not serve the zip.

  With `--print-address` the address is printed after check 4, with when it was issued and a sentence that the
  token that asked for it is already revoked. The address carries a credential of GitHub's own: it is printed
  only with the flag, for your own private browser window (not signed in to GitHub), and nowhere else; do not
  paste it anywhere but there. A Location that is not accepted, or a fetch that failed, never prints it.

  An Intermediary that holds no commit (part a did not run for the prefix) is refused (exit 2); a head read
  that GitHub answers with a refusal or a server error is a failed check, not a refusal.

Every token the probe mints is narrowed to the repositories and permissions of its one call and revoked after
it; GitHub's answer to each revocation is read, and "token not revoked: HTTP n" fails the run. No token, ID
token or key reaches the output or a log. The runner's run logs are deleted after a run; a Customer's run logs
stay.

Exit code 0 means every check passed or was skipped. 1 means a check failed, a token was not revoked, the stack
is not `dev`, no organization is configured, the runner is not configured for part a, or the exchange port
cannot be bound. 2 means a wrong invocation (with the usage; an option of another part, or one of S6's
`--scan`, `--customer`, `--tampered-ref`, is one), a file that cannot be read (the probe names the file's role,
never what it holds), or a refusal named above ("Refused: ..."), which is 1 instead when a token was not
revoked.

Lookups of a repository by name use a metadata-read token of the installation, as in S6, because the
repository's ID is what is being looked up; every other token is narrowed to its repositories.

**Record the Outcome** in `spec-s7-spike-job-first-on-github.md`: each part's lines, which way gave one commit
(and the dates GitHub answered), the first handover's pull request, the fallback's check 9 and 10 answers if it
ran, what the Final Merge's branch and GitHub's compare answer showed for both sources, the two signed-out
fetches' status, content type, file name and size (token alive, token revoked), and the answer after the wait.

**Tear down** by hand; the probe deletes none of this:
- in `vibefix-dev`, the `s7-…-intermediary` and `s7-…-working` repositories, and every run under the runner's
  Actions;
- in the repository used as `--source`, the `vibefix/final-s7-…` branches and the `vibefix` runs (and the
  repository itself, if it was made for the spike);
- nothing of S6's setup: the runner and the Source App stay for Story 26's work.

## Email locally

The backend sends email as External Operations over SMTP (AD-6, AD-27). On this stack the SMTP
server is Mailpit: open <http://localhost:8025> to read every message, with its text and HTML parts.
The email lane polls every 30 seconds, so a message appears within about half a minute. While
Mailpit is down, emails wait and retry (30 s, doubling, 8 attempts). A backend run outside Compose
uses `localhost:1025`, the same Mailpit.

In production the server is the provider chosen at deployment (Resend or Brevo): set
`vibefix.email.smtp.host`, `port` and `vibefix.email.link-base-url`, and put the credentials in the
secret files `smtp-username` and `smtp-password`. The `prod` profile refuses to start without a host.
The daily budget is `vibefix.email.daily-budget` (100, Resend's free tier); past it, email waits
for the next UTC day, and the send that crosses 80% records the `notification.email_budget_80` alert.

## Parked for later (`later/`)

Until the application works in this dev environment, the stack leaves out the production shape and
CI runs nothing. `later/` keeps the files, and git keeps the full stack (`git show
4c64ceb:deploy/compose.yaml`):

```text
later/ci.yml            the CI workflow: build and tests, gitleaks, smoke test + OWASP ZAP, actionlint,
                        image publication to GHCR (move it back to .github/workflows/ to run it)
later/caddy/            image vibefix-web: the built SPA behind Caddy, security headers, 15 MB cap
later/egress/           image vibefix-egress: Squid, the only way out for sandbox and checker
later/smoke.sh          checks of the full stack (networks, isolation, headers)
later/zap/rules.tsv     OWASP ZAP baseline: the alerts ignored, each with its reason
later/root.dockerignore the repository root's .dockerignore, for the vibefix-web build
```

These files still name their old paths (`deploy/caddy`, `deploy/egress`, `deploy/smoke.sh`); they
work again once moved back. They return in Epic 18, after checkpoint 1 and before the production
host (Story 13.1): CI in Story 18.1, `sandbox` and `egress` in 18.2, `checker` in 18.3, and the
Caddy edge with the ZAP baseline in 18.4. Until then, work the architecture puts in the sandbox
(image re-encoding and preview checks -- nothing clones a repository or builds a ZIP since Stories
23.1 to 23.10) runs in-process through `SandboxJobs` on this stack; the `prod` profile refuses that
mode. Use test repositories and files only.
