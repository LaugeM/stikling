# The MCP connector

How ChatGPT and Claude read a collection through Stikling. The rules in [CODING_STANDARDS.md](../../CODING_STANDARDS.md) and the API notes in [api.md](api.md) apply too.

## What it is

`/mcp` is an MCP server on the API (`Mcp/`, the ModelContextProtocol.AspNetCore package). It is stateless: every call is a POST that stands on its own. GET and DELETE answer 405. It is only mapped when `Mcp:Enabled` is true, and is off by default, so without it `/mcp` is 404.

## Signing in

Clerk is the OAuth server. ChatGPT or Claude send the person to Clerk, and get an access token for `Mcp:Resource` (`https://api.stikling.app/mcp` unless set), which they send as a bearer token.

- The token is checked by the `McpBearer` scheme in `Auth/ClerkAuthentication.cs`. It has to be for the audience in `Mcp:Resource`.
- The app's own scheme turns `at+jwt` tokens away, and `McpBearer` only takes them, so a session token can't be used on `/mcp` and an access token can't be used anywhere else.
- Scopes are `plants:read` (needed on every call) and `care:append` (no tool uses it yet).
- The metadata that tells a client where to sign in is at `/.well-known/oauth-protected-resource/mcp`, served by the MCP package's own scheme, which also answers a call without a token with a 401 pointing at it.
- `Mcp:AllowedPeople` is a list of Clerk user ids. Anyone else gets 403 before the database is read. Set it in Azure, never in the repo.

`McpAccess` has the policy and `McpOptions` the settings.

## The grant

`McpGrants` finds who is calling on every call. The Clerk user id has to belong to a person who has opened the app (nothing is made for someone who hasn't). The first call makes a row in `McpGrants` for the one collection the person owns, with `Europe/Copenhagen` as the time zone, and there has to be exactly one. Turning `Enabled` off cuts access at once, since the row is read on every call, and it is never made again. The time zone is what "the last 14 days" counts in.

The tools read through `CollectionWriter.ReadAsync`, so the person needs the `View` right in the collection at that moment.

## Limits

30 calls a minute after a burst of 30 (`RequestLimits:McpBurst` and `McpPerMinute`), and a body of at most 16 KB (413 above that).

## The tools

Both are read only. When the grant or the collection can't be used, the answer is a sentence saying why.

- `find_plant(query)`: up to 5 candidates (id, name, place, number) and how many matched in all, from Core's `PlantFinder`. The description tells the model to ask which plant the person means when there is more than one or the match isn't exact.
- `recent_care(plantId, days = 14)`: the plant's care entries from the last `days` days (at most 60) by the grant's clock, newest first, at most 30. Each has the date, what was done, an amount, a moisture reading or reservoir level where there is one, and the note. The logic is Core's `RecentCare`.

## Tests

`McpAuthTests` covers the sign-in and `McpToolTests` the tools, the 405, the 413 and `Mcp:Enabled`, with `ApiFactory.McpTokenFor` making access tokens.
