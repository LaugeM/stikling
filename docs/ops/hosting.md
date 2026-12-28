# Hosting

The app is static files on GitHub Pages at https://stikling.app. The sync API runs on Azure, described in Bicep in `infra/`:

- **Container Apps** runs the API from the image the workflow pushes to `ghcr.io/laugem/stikling-api`. It answers on two names, `api.stikling.app` for the app and `share.stikling.app` for the public pages of share links. They are the same container app, and `Share__Host` and `Share__BaseUrl` tell the API which is which. It sleeps when nobody uses it, so the first request after a quiet spell waits a few seconds. `apiMinReplicas = 1` in `infra/main.bicepparam` keeps one copy awake instead, for about $4 a month. Together with the database that comes to more than the monthly budget, so it stays at 0. A startup and a liveness probe ask `/health/live`, which doesn't touch the database, and a readiness probe asks `/health`, which does. The startup probe gives the API about 3 minutes to apply its migrations and start listening.
- **Azure SQL** on the Basic tier, about $5 a month, which is always on and holds up to 2 GB. It used to be on the free serverless offer, but that paused after about 20 minutes without use and took close to a minute to wake, so a sync after a break waited that long. Each time the API started it woke the database too, so bots hitting the API used most of the month's free amount in the first four days of October.
- **Log Analytics** for the API's logs, capped at 0.15 GB a day so it stays inside the free 5 GB a month.
- **Blob Storage** for the photo images.
- **Key Vault** (`kvstikling` and a part that is fixed per resource group) holds the secrets: the key invite links are encrypted with, the private key for push notifications, and the tokens for Trefle and Pl@ntNet. Its name is the `keyVaultName` output of the deploy. It uses Azure role-based access, and the API's identity may read secrets from it. The notification job's identity may read only `vapid-private-key`. Purge protection is on, so a deleted vault or secret can be recovered for 90 days and can't be purged before that. It can't be turned off again. The secret is read when a revision of the API or a run of the job starts, so the Standard tier, which charges per 10,000 operations, costs next to nothing.
- **A Container Apps job**, `stikling-notify`, sends the daily notifications. It is the API's image started every 15 minutes with the argument `send-notifications`, and it runs for a few seconds and exits. That is about 2,900 runs a month, well inside Container Apps' free grant. It only exists once notifications are turned on, see below. It has an identity of its own, `id-stikling-notify`, which can read the database and the VAPID key and nothing else, once it has its user in the database (see "The notification job's identity").
- **A budget** of 50 kr. a month on the subscription. The subscription bills in Danish kroner, so the budget's amount is in kroner too, and an amount written as dollars would be read as kroner. 50 kr. is about $8 a month, or $96 a year, against the $100 a year from Azure for Students. It emails support@stikling.app at half and all of the monthly amount, and runs the cost stop below.

Nothing has a password. The API signs in to the database and storage as its own managed identity (`id-stikling-api`), which is also the database's admin until an Entra group takes that over (see "Looking at the database"), so the API applies its migrations when it starts. GitHub Actions deploys as another identity (`id-stikling-deploy`) that trusts the main branch of this repository. It can change the Container App, the notification job and the environment, but not the database, the storage or who has access to them.

Sign-in goes through Clerk's production instance on `clerk.stikling.app`, with Google, Facebook and Discord set up with our own credentials from Google Cloud, Meta for Developers and Discord's developer portal. The free Clerk plan allows three social sign-ins.

The Android app signs in through the OAuth application "Stikling for Android" in the same instance, a public client with the redirect `https://stikling.app/auth/android-callback`. Its client id is `clerkAndroidClientId` in `infra/main.bicepparam`, which the API gets as `Clerk__AndroidClientId`. The API only takes the app's access tokens when they were issued to that client (see [api.md](../dev/api.md)), so a new OAuth application for the app means changing it there and deploying the Bicep.

## The cost stop

A budget can only send emails, and when the Azure for Students credit runs out, the whole subscription is switched off. So `infra/cost-stop.bicep` stops the API when the month's budget is spent. The app keeps working on each device, and changes wait there until the API is back. At 02:00 UTC on the 1st of each month, a second Logic App starts the API again if it is stopped, which also undoes a stop made by hand. An API that is starting, updating or failed is left alone.

The stop also switches the notification job to manual, clearing its schedule, so it stops running every 15 minutes, and the start on the 1st puts it back on its schedule. The start does that every month, not only after a stop, so a hand deploy can't leave the job on manual for long. Doing it when the job is already on its schedule changes nothing.

The database can't be stopped. Basic is always on and is already the cheapest tier, and a database that has been on a paid tier can't go back to the free offer. It costs about $0.16 a day whatever happens, so a month that reaches the budget early can still end a few dollars over it. In a normal month the API costs nothing, since Azure's free amount for Container Apps covers about 200 hours of it being awake, so the stop is there for something unusual like a bot keeping it busy or a bug that makes the app sync in a loop.

Every stop and start of the API sends an email to the budget's addresses, and so does one that fails. Switching the job only sends an email when it fails. A run of either Logic App that fails sends an email too (`stikling-cost-stop-run-failed` and `stikling-month-start-run-failed`, a metric alert on failed runs for each), which also catches a run that never reached Azure's management API, like one whose sign-in failed. Azure works out costs several hours late, so the stop comes up to a day after the line is crossed.

While the API is stopped, a new version can't be checked after it's deployed, so the workflow's last step fails. To bring it back before the 1st, open `logic-stikling-month-start` in the portal and click Run on its overview page.

## Deploying a new version

Merging to main does it. Every run, pull requests included, first looks for secrets with gitleaks, builds the Bicep, fails on NuGet packages with known vulnerabilities, and runs the JS and Python tests next to the .NET ones. On main, the workflow then:

1. Pushes the API's image, tagged with the commit.
2. Moves the Container App to it, unless the API already runs a newer commit of main.
3. Waits until `/health` answers healthy with the new commit in its `X-Stikling-Commit` header, so it knows the new revision is the one answering and not the old one.
4. Moves the notification job to the same image, and points the `main` tag at it.
5. Deploys the app to GitHub Pages, after the API, so the app never reaches people before the API it expects. It skips this when the site already serves a newer commit (the `stikling-release` meta tag on the front page), and one Pages deploy runs at a time.

Every action in the workflow is pinned to the commit of a release, and Dependabot proposes new versions of them and of the NuGet packages each week.

## Security headers

GitHub Pages can't send headers, so the app's Content Security Policy is a meta tag that `.github/scripts/prepare-pages.py` adds to every page at deploy. It allows the app's own files and the outside services it talks to: Clerk and the API (taken from `appsettings.Production.json`), Cloudflare Turnstile for Clerk's bot check, Google's sign-in and Photos picker, and Pl@ntNet. Images may also come from the API (photos of a plant someone sent) and from the share host, `share.stikling.app` (a friend's covers on Compare); `ContentSecurityPolicyTests` checks both are in `img-src`. Inline scripts are allowed by their hash, worked out at deploy. Locally there is no policy, since the dev server adds scripts of its own.

The Android app's App Link (`https://stikling.app/auth/android-callback`, where its sign-in comes back) is verified through `/.well-known/assetlinks.json`, which names the package `app.stikling` and the SHA-256 fingerprint of the app-signing key. The Pages upload leaves out hidden files and folders unless `include-hidden-files` is on, which it is in `deploy.yml`, so `prepare-pages.py` stops the build when the file is missing or anything else hidden is in the site. A new app-signing key needs its fingerprint added there before the app signed with it is released.

A feature that loads a script, a frame or an image from a new place, or calls a new service from the browser, has to add it there. Otherwise it works locally and is blocked on stikling.app. To check, publish, run the two steps from the workflow, serve `release/wwwroot` and look for "Content Security Policy" in the console.

`'unsafe-eval'` is in the policy for h264-mp4-encoder, the time-lapse encoder for browsers without WebCodecs, like Firefox on Android, which can't load without it. A meta tag can't set `frame-ancestors`, so another site can still put the app in a frame.

The API sends HSTS for a year and `X-Content-Type-Options: nosniff` on everything. Attached files and the photos the app fetches come with `Content-Disposition: attachment`, so a PDF opened from its API address is downloaded rather than shown on the API's origin. The photos of the share and public pages stay inline, since people open them in a tab.

## Changing the Azure resources

The Bicep isn't deployed by the workflow, since that would need the right to hand out roles. The workflow only builds it, with Bicep 0.49.2 or newer, which has the types for every API version used (`az bicep upgrade`). Deploy it from your own machine after `az login`:

```bash
az deployment sub create --location polandcentral --template-file infra/main.bicep --parameters infra/main.bicepparam
```

Changes to the subscription need Microsoft's own multi-factor sign-in, not the school's. The Windows sign-in broker hands out a token without it, so use `az login --use-device-code` in a browser that is already signed in to the portal with it. In Git Bash, set `MSYS_NO_PATHCONV=1` before a command with `--scope /subscriptions/...`, or the path gets rewritten.

## Setting it up from nothing

This is also the way to move it to another subscription or region. For another region, change `location` in `infra/main.bicep` and delete `rg-stikling` first, since a resource group can't move and the storage and SQL names would clash with the old ones.

`githubRepository` in `infra/main.bicepparam` has the ids GitHub puts in the Actions sign-in token, as `owner@ownerId/name@repositoryId`. They come from `gh api repos/LaugeM/stikling --jq '.owner.id, .id'`. A new or renamed repository has to update it, or the API deploy fails to sign in to Azure.

1. Register the resource providers once:
   `az provider register --namespace Microsoft.App`, and the same for `Microsoft.Sql`, `Microsoft.Storage`, `Microsoft.OperationalInsights`, `Microsoft.ManagedIdentity`, `Microsoft.Logic`, `Microsoft.Insights` and `Microsoft.KeyVault`.
2. Deploy without the API's domain, and with a sample image, since the workflow hasn't pushed one yet:
   add `--parameters apiDomain='' shareDomain='' apiImage=mcr.microsoft.com/dotnet/samples:aspnetapp` to the command above. The outputs have the values for the next two steps.
   The API's part of this first deploy fails, since the container app points at the `invite-token-key` secret and the vault was only just made. Put the key in the vault as described under "The invite key" below, and run the same deploy again.
3. At the DNS host for stikling.app, add a CNAME record `api` pointing at `apiDnsTarget`, and a TXT record `asuid.api` with `apiDomainVerificationId`. For the share domain, add a CNAME record `share` pointing at the same target, and a TXT record `asuid.share` with the same verification id (`shareDnsTarget` and `shareDomainVerificationId` are the same values as the API's, since it is the same container app).
4. Deploy again with `apiCertificateIssued=false shareCertificateIssued=false` and the sample image, which adds the domains and asks for their certificates. When both certificates show as succeeded under the Container Apps environment in the portal, deploy once more with only the sample image, which uses them. Set `shareCertificateIssued` to `true` in `infra/main.bicepparam` as well, as it is `false` there until then.

   On an API that is already running, only the share domain is new. Add its two DNS records first, since the deploy fails without them, then deploy with `shareCertificateIssued=false` (the default in `infra/main.bicepparam`), wait for the certificate, and deploy again with `shareCertificateIssued=true`. The `Share__Host` and `Share__BaseUrl` settings come with the same deploy.
5. In the repository settings, under Secrets and variables, then Actions, add the secrets `AZURE_CLIENT_ID` (the `deployClientId` output), `AZURE_TENANT_ID` and `AZURE_SUBSCRIPTION_ID`. They aren't passwords, but as secrets they're hidden in the workflow's logs, which anyone can read. Until they're there, the API deploy fails and the rest of the workflow carries on.
6. Run the workflow on main. The first time, the API deploy fails because the image it just pushed is private. Make the `stikling-api` package public under Packages on GitHub, so Container Apps can pull it without a password, and run the failed job again.

From then on the command above works with the defaults.

For the app itself, the domain is set under Pages in the repository settings, with the four A records GitHub lists for an apex domain.

## The invite key

Invite links are kept as the SHA-256 of the token, which is how an invite is found, and the token encrypted with AES-GCM under a key of 32 random bytes, so people who manage the collection can be shown the link again. The key is the `invite-token-key` secret in the Key Vault, which the API gets as `Invites__TokenKey`. Unlike the other secrets it can't be turned off: the API doesn't start without it, before it touches the database. Locally the key is in `appsettings.Development.json`, and the tests set their own in `ApiFactory`.

`<vault>` is the vault's name, found the way it is under notifications below.

1. Give yourself the right to write secrets, if you haven't (step 2 under notifications).
2. Make the key and store it, in PowerShell:
   `az keyvault secret set --vault-name <vault> --name invite-token-key --value ([Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))`
3. Deploy the Bicep. That adds the secret and `Invites__TokenKey` to the API that is running. The API from before this ignores the setting.
4. Only then merge the change that encrypts the tokens, so the workflow moves the API to an image that needs the key.

The secret has to be in the vault before the deploy in step 3, since the container can't start a revision that points at a secret that isn't there. If the image with the change were deployed without the key, its revision would stop at start with an error naming `Invites:TokenKey`, before it migrates anything.

On its first start with the change, the API moves the invites that are there. One migration adds the hash and the column for the encrypted token, and works out the hash in SQL. Encrypting needs the key, which SQL doesn't have, so the API then encrypts each token itself, and a second migration drops the plain column. That migration refuses to run while any token is still in plain text, so a step that went wrong stops the start instead of losing a link.

While the new revision starts, the old one still answers. From the first migration until traffic moves, the old revision can't make invites, and after the second it can't open them either. That lasts a minute or so, and nothing is lost, since what fails is a request and not stored data.

Never change the key while there are open invites. Each time it starts, the API reads the newest open invite with the key, and with another key it stops with an error saying the key doesn't fit. That is on purpose, so a wrong key is found at once and not when someone presses Show link. Closed invites are never shown, so they aren't checked. If the key is lost, the open invites can still be used, but their links can't be shown again and the API won't start with a new key. The way out is to withdraw the open invites in the database (`UPDATE Invites SET RevokedAt = SYSUTCDATETIME() WHERE UsedAt IS NULL AND RevokedAt IS NULL`, see "Looking at the database"), store a new key and restart the API. That ends the links people were sent, so it is only for when the key is gone.

## Turning on notifications

The notification endpoints answer 503, and there is no job, until the server has a pair of VAPID keys. The private key is a secret, so it goes in the Key Vault by hand and never in the repository. In the commands, `<vault>` is the Key Vault's name, which starts with `kvstikling`. Get it from the deploy's output with `az deployment sub show --name main --query properties.outputs.keyVaultName.value -o tsv` (use the name `az deployment sub list -o table` shows for the deploy), or with `az keyvault list -g rg-stikling --query [].name -o tsv`.

1. Deploy the Bicep as usual. It creates the vault. `vapidPublicKey` is still empty, so there is no job yet.
2. Give yourself the right to write secrets:
   `az role assignment create --role "Key Vault Secrets Officer" --assignee "$(az ad signed-in-user show --query id -o tsv)" --assignee-principal-type User --scope "$(az keyvault show --name <vault> --query id -o tsv)"`
3. Make the keys: `npx web-push generate-vapid-keys --json`.
4. Store the private key: `az keyvault secret set --vault-name <vault> --name vapid-private-key --value <privateKey>`.
5. Put the public key in `vapidPublicKey` in `infra/main.bicepparam`, commit it, and deploy the Bicep again. That adds the secret and the settings to the API, and creates the job.
6. Check that it runs: `az containerapp job execution list --name stikling-notify --resource-group rg-stikling -o table` after 15 minutes. Then run `logic-stikling-month-start` once from the portal, which should succeed and leave the job on its schedule.

Changing the keys makes every device's subscription invalid, so people have to turn notifications on again.

Costs: the job runs about 2,900 times a month for a few seconds each, which is inside Container Apps' free grant. The Key Vault Standard tier charges per 10,000 operations, and the secret is only read when a revision of the API or a run of the job starts.

## Turning on Trefle for the plant facts card

The "About this species" card always asks Wikipedia. It only asks Trefle (trefle.io, data under CC BY 4.0) when the API has a token for it, and without one the card is Wikipedia only, so nothing breaks. The token is a secret, so it goes in the Key Vault by hand, the same way as the VAPID key above. Trefle's free plan is enough, and the API keeps answers for a week, so it asks little. Never put the token in the repository.

1. Make an account on trefle.io and copy the token. Use a server token, not one for browsers.
2. Store it: `az keyvault secret set --vault-name <vault> --name trefle-token --value <token>`.
3. Set `plantFactsTrefleOn` to `true` in `infra/main.bicepparam`, commit it, and deploy the Bicep again. That adds the secret and `PlantFacts__TrefleToken` to the API.

To turn it off, set it back to `false` and deploy again.

## Turning on plant identification

`POST /identify` answers 503 until the API has a Pl@ntNet key. The key is a secret, so it goes in the Key Vault by hand and never in the repository. Get a free key at my.plantnet.org. Its free plan allows 500 identifications a day, which is what `Identification:DailyLimitTotal` keeps to (each person gets `DailyLimitPerPerson`, 10). `<vault>` is the vault's name, found the way it is under notifications.

1. Give yourself the right to write secrets, if you haven't (step 2 under notifications).
2. Store the key: `az keyvault secret set --vault-name <vault> --name plantnet-api-key --value <key>`.
3. Set `identificationOn` to `true` in `infra/main.bicepparam`, commit it, and deploy the Bicep. That adds the secret and `Identification__PlantNetApiKey` to the API.

Turn it on only after step 2, since the container can't start a revision that points at a secret that isn't there. To turn it off again, set `identificationOn` back to `false` and deploy. The photo is passed on to Pl@ntNet and never stored. The API's client has no logging, because the key is in the address of each request.

## Turning on the /mcp connector

`/mcp` lets ChatGPT and Claude read and log care for a collection, see [mcp.md](../dev/mcp.md). It is only for the people on a list of Clerk user ids, and answers 404 until the list has someone. The ids are secrets in the Key Vault, named `mcp-allowed-people-0`, `mcp-allowed-people-1` and so on, and `mcpAllowedPeopleCount` in `infra/main.bicepparam` says how many there are. Never put an id in the repository, the deploy command or a pull request.

1. Give yourself the right to write secrets, if you haven't (step 2 under notifications).
2. Store each id without it landing in the shell history. In PowerShell: `$id = Read-Host -AsSecureString "Clerk user id"`, then `az keyvault secret set --vault-name <vault> --name mcp-allowed-people-0 --value ([Net.NetworkCredential]::new('', $id).Password) --query name -o tsv`, and the same with `-1` for the next person. In Bash, `read -rs id` and `--value "$id"`, with `unset id` after. `--query name` keeps the value out of the output.
3. Set `mcpAllowedPeopleCount` in `infra/main.bicepparam`, commit it, and deploy the Bicep. That adds the secrets, `Mcp__Enabled` and `Mcp__AllowedPeople__<n>` to the API.

The secrets have to be in the vault before the deploy, since the container can't start a revision that points at a secret that isn't there. To add a person, add the next secret and raise the count. To turn the connector off, set the count to 0 and deploy, or turn `Mcp__Enabled` off on the container app to cut access at once. A deploy goes back to what the Bicep says.

The access token has to be for the audience in `Mcp:Resource`, `https://api.stikling.app/mcp`. If sign-in finishes but every call gets 401, look at the `aud` of the token Clerk issues first.

## Error reports

There is no error tracker. Sentry was removed in December 2026, since it was the one outside service that could follow someone through the app, and Stikling doesn't track people. The API's errors are in its logs in Log Analytics. Problems in the app reach us when someone uses Write to me.

## Why SQL and Key Vault are on the public network

Both the SQL server and the Key Vault answer on public addresses. This was looked at in November 2026 and left as it is. What protects them:

- **SQL**: no SQL logins exist, only Microsoft Entra sign-in with the API's identity as the admin (`azureADOnlyAuthentication`). The only firewall rule is the one that lets Azure's own services through (`0.0.0.0`). Anyone can reach the port, but nobody can sign in without a token for that identity, and the connection is TLS 1.2 or newer.
- **Key Vault**: role-based access only. The API's identity may read its secrets, and the notification job's identity only the VAPID key. Nothing is reachable without a token for one of them.

Private endpoints would close the public port, but they don't fit:

- **The environment would have to be recreated.** `cae-stikling` has no virtual network, and an environment's network can't be added after it is created. A new one needs a VNet and a subnet, which means new certificates, new domain bindings on `api` and `share`, new DNS records and downtime while it moves.
- **Cost.** A private endpoint is about $0.01 an hour, so about $7 a month each. Two of them, plus a private DNS zone for each (`privatelink.database.windows.net` and `privatelink.vaultcore.azure.net`), come to about $15 a month. That is nearly twice the whole budget of about $8, and the budget is already used by the database. The VNet itself is free.
- **Your own access.** Looking at the database or setting a secret from your machine (the last section above, and `az keyvault secret set`) would need a VPN or a machine inside the network, which is more cost and more setup.

The cost stop and the deploy identity don't depend on the database or the vault. They only use Azure's management API, so they would have kept working.

Locking the Key Vault down with network rules that allow trusted Azure services only is free, but it was left out. The API's secret references are read by the Container Apps platform, which isn't on the vault's list of trusted services, so a revision could fail to start. It would also block `az keyvault secret set` from a home address. Neither can be checked without deploying, so it stays open until there is a way to test it on a copy.

If the budget grows or the app gets real money behind it, revisit this.

## Looking at the database

Until the steps below are done, only the API's identity can sign in to the database, since it is the server's Entra admin. To look at it then, make your own account the admin for a while under Microsoft Entra ID on the SQL server in the portal, and set it back to `id-stikling-api` afterwards. The API can't reach the database while you are the admin, so the app can't sync until it is set back.

### Moving the admin to a group

An Entra group as the admin, with the API as a user in the database, lets a person in the group look at the database while the API keeps running. The order matters: the API keeps its admin rights through the group until it has a user of its own.

1. Make the group, and note its `id`:
   `az ad group create --display-name sql-stikling-admins --mail-nickname sql-stikling-admins`
2. Add yourself and the API's identity to it:
   `az ad group member add --group sql-stikling-admins --member-id "$(az ad signed-in-user show --query id -o tsv)"`
   `az ad group member add --group sql-stikling-admins --member-id "$(az identity show -g rg-stikling -n id-stikling-api --query principalId -o tsv)"`
3. Set `sqlAdminGroupName = 'sql-stikling-admins'` and `sqlAdminGroupId` to the group's id in `infra/main.bicepparam`, commit it and deploy the Bicep. The API is still an admin through the group, so it keeps working.
4. Sign in to the database as yourself (the server name is the `sqlServerName` output), for example with the query editor in the portal or the ODBC version of `sqlcmd -S <server>.database.windows.net -d stikling -G -I`, and give the API and the notification job users of their own. The SID is the client id of each identity (the `apiIdentityClientId` and `notifyIdentityClientId` outputs), so SQL doesn't need to look them up in Entra:

   ```sql
   DECLARE @api nvarchar(100) = CONVERT(nvarchar(100), CAST(CAST('<apiIdentityClientId>' AS uniqueidentifier) AS varbinary(16)), 1);
   EXEC('CREATE USER [id-stikling-api] WITH SID = ' + @api + ', TYPE = E');
   ALTER ROLE db_owner ADD MEMBER [id-stikling-api];

   DECLARE @notify nvarchar(100) = CONVERT(nvarchar(100), CAST(CAST('<notifyIdentityClientId>' AS uniqueidentifier) AS varbinary(16)), 1);
   EXEC('CREATE USER [id-stikling-notify] WITH SID = ' + @notify + ', TYPE = E');
   ALTER ROLE db_datareader ADD MEMBER [id-stikling-notify];
   ALTER ROLE db_datawriter ADD MEMBER [id-stikling-notify];
   ```

   `db_owner` is what the API needs to apply its migrations.
5. Take the API out of the group, so it is only the owner of this one database:
   `az ad group member remove --group sql-stikling-admins --member-id "$(az identity show -g rg-stikling -n id-stikling-api --query principalId -o tsv)"`
   Restart the API's revision and check that `/health` still answers healthy. If it doesn't, add it to the group again while you look.

From then on, anyone in the group can sign in to the database as themselves, and the API isn't affected.

### The notification job's identity

The job runs as the API's identity until `notifyOwnIdentity` is on. Its own identity, `id-stikling-notify`, exists from the first deploy with this setting, but it can't sign in to the database before it has a user there. Once step 4 above has made that user, set `notifyOwnIdentity = true` in `infra/main.bicepparam`, commit it and deploy the Bicep. Then check that a run succeeds: `az containerapp job execution list --name stikling-notify --resource-group rg-stikling -o table` after 15 minutes. To go back, set it to `false` and deploy again.
