# Previews of pull requests

A pull request that changes the web app, the shared rules it builds on, or the scripts that make the site gets a preview of the web app at `https://pr-<number>.stikling-previews.pages.dev`. The list of such paths is `PREVIEW_PATHS` in `.github/scripts/ci_scope.py`. `.github/workflows/deploy.yml` publishes the web app once, and puts the preview on Cloudflare Pages from that output, with the link in a comment on the pull request. Each push updates the same address. `.github/workflows/preview.yml` deletes the preview when the pull request is closed.

GitHub sends the comment as a mail the first time, so write what to try in the description before you open the pull request. Put it under the heading `## What to try`, with the pages to open and what should be different there. A page written as `` `/light-map` `` becomes a link to it in the preview. Without the heading the comment has the description's first paragraph. A later push updates the comment without a new mail.

- Anyone with the link can open it. Never put real data in a build.
- There is no sign-in, sync or Google Photos. `.github/scripts/prepare-preview.py` empties the settings, so a preview can't reach the real API. Try changes to those as described in [sign-in.md](sign-in.md).
- It doesn't work offline, and a change to `service-worker.published.js` can't be seen in it. The preview uses the service worker from development, so a reload always shows the newest version.
- What you add is stored in the browser for that address only. Each pull request starts empty.
- Pull requests from forks and from Dependabot have no preview, since they get no secrets.

The project on Cloudflare is `stikling-previews`, on the free plan. The workflow uses the repository secrets `CLOUDFLARE_ACCOUNT_ID` and `CLOUDFLARE_API_TOKEN`. The token may only edit Cloudflare Pages and expires on 1 January 2028. Make a new one under API Tokens in Cloudflare with an account policy for Cloudflare Pages, and replace the secret.
