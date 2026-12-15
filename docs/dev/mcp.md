# The MCP connector

How ChatGPT and Claude read a collection through Stikling. The rules in [CODING_STANDARDS.md](../../CODING_STANDARDS.md) and the API notes in [api.md](api.md) apply too.

## What it is

`/mcp` is an MCP server on the API (`Mcp/`, the ModelContextProtocol.AspNetCore package). It is stateless: every call is a POST that stands on its own. GET and DELETE answer 405. It is only mapped when `Mcp:Enabled` is true, and is off by default, so without it `/mcp` is 404.

## Signing in

Clerk is the OAuth server. ChatGPT or Claude send the person to Clerk, and get an access token for `Mcp:Resource` (`https://api.stikling.app/mcp` unless set), which they send as a bearer token.

- The token is checked by the `McpBearer` scheme in `Auth/ClerkAuthentication.cs`. It has to be for the audience in `Mcp:Resource`.
- The app's own scheme turns `at+jwt` tokens away, and `McpBearer` only takes them, so a session token can't be used on `/mcp` and an access token can't be used anywhere else.
- Scopes are `plants:read` (needed on every call) and `care:append`. The policy on `/mcp` only needs `plants:read`, so each tool that writes checks `care:append` itself (`McpGrants.FindForWritingAsync`) before anything is read. A token without it gets a sentence, not an error.
- The metadata that tells a client where to sign in is at `/.well-known/oauth-protected-resource/mcp`, served by the MCP package's own scheme, which also answers a call without a token with a 401 pointing at it.
- `Mcp:AllowedPeople` is a list of Clerk user ids. Anyone else gets 403 before the database is read. Set it in Azure, never in the repo: the ids are Key Vault secrets and the Bicep passes them on (docs/ops/hosting.md, "Turning on the /mcp connector").

`McpAccess` has the policy and `McpOptions` the settings.

## The grant

`McpGrants` finds who is calling on every call. The Clerk user id has to belong to a person who has opened the app (nothing is made for someone who hasn't). The first call makes a row in `McpGrants` for the one collection the person owns, with `Europe/Copenhagen` as the time zone, and there has to be exactly one. Turning `Enabled` off cuts access at once, since the row is read on every call, and it is never made again. The time zone is what "the last 14 days" counts in.

The tools read through `CollectionWriter.ReadAsync`, so the person needs the `View` right in the collection at that moment.

## Limits

30 calls a minute after a burst of 30 (`RequestLimits:McpBurst` and `McpPerMinute`), and a body of at most 16 KB (413 above that).

## The tools

`find_plant` and `recent_care` only read. `log_care` and `log_pest_treatment` write. When the grant or the collection can't be used, the answer is a sentence saying why. The answers are English text for the model, which passes them on in the person's language, so they are not in the `.resx` files.

- `find_plant(query)`: up to 5 candidates (id, name, place, number) and how many matched in all, from Core's `PlantFinder`. The description tells the model to ask which plant the person means when there is more than one or the match isn't exact.
- `recent_care(plantId, days = 14)`: the plant's care entries from the last `days` days (at most 60) by the grant's clock, newest first, at most 30. Each has the date, what was done, an amount, a moisture reading or reservoir level where there is one, and the note. The logic is Core's `RecentCare`.
- `log_care(plantId, kind, moisture, note, again)`: saves one watering, or one moisture reading from 0 to 10, dated today by the grant's clock. It writes through `CollectionWriter.WriteAsync`, so the person needs the `Edit` right at that moment, and nothing is saved on any path that answers with a sentence. A watering never logs a feed: it is saved through `CareService.LogWateringsAsync` with no feed, and when the plant usually gets one with its watering the answer says so, so the model asks whether it was fed and points to the app.
- `log_pest_treatment(plantIds, caseId, pest, used, asPlanned, extra, daysBeforeEating, notes, again)`: saves a treatment on the open pest case that covers the plants. It follows Core's `SprayDraft`, which decides everything and saves nothing: the plan step and round, a question to confirm the step or say what was used, which case when several cover the plants, and a new case only when the pest is given. It never treats a case that is being watched, or one that already has a treatment today. The step a person put off in the app counts as put off here too.

## Receipts

Every write saves a row in `McpReceipts` in the same transaction as the records: the tool, a hash of its arguments (`McpReceipts.Hash`), and the records written with their change numbers. The same call within 2 minutes is not saved unless `again` is true, and a person gets 30 writes a day by the grant's clock. Both answer with a sentence. Receipts go with the person when the account is deleted. They are only kept on the server and are not a synced record.

## Tests

`McpAuthTests` covers the sign-in and `McpToolTests` the read tools, the 405, the 413 and `Mcp:Enabled`, with `ApiFactory.McpTokenFor` making access tokens. `McpWriteToolTests` covers the write tools. The pilots in `ApiFactory` are shared by every test in a run and receipts count toward the daily limit, so `McpWriteToolTests` makes plants of its own for each test, writes at most 12 times as `McpPilot`, and only uses `McpPilot3` for the limit.
