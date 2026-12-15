# Requests for someone's data

The privacy page tells people to write to support@stikling.app about their data. This is what to do when someone asks for a copy of it. Answer within a month, which is the deadline under the GDPR.

## Point them to the button

*Download your data* on the Account page in Settings gives a ZIP of everything the server holds about the person who is signed in: their account, collections, every record including deleted ones, settings and photos, plus what Clerk has about them. Being signed in is what proves who they are, so this is the answer to almost every request.

If they signed up with Google, Facebook or Discord and lost that account, they can still sign in with the code Clerk emails to their address, as long as they can read that email.

## If they can't sign in

1. Look the account up in Clerk's dashboard, under Users, by the email address they gave.
2. Reply only to the email address on that account. If the request came from another address, don't answer it there, not even to say whether an account exists. Write to the account's own address instead and ask them to confirm the request from there.
3. Once they have confirmed from that address, make the export by hand. Copy what Clerk shows on the user's page (email addresses, name, connected accounts, sessions), and note the user id that starts with `user_`.
4. Sign in to the database as described under "Looking at the database" in [hosting.md](hosting.md), and run these with that user id. They cover every table that holds something about a person or their collections:

   ```sql
   DECLARE @clerk nvarchar(450) = 'user_...';
   DECLARE @person uniqueidentifier = (SELECT Id FROM People WHERE ClerkUserId = @clerk);
   DECLARE @collections TABLE (Id uniqueidentifier PRIMARY KEY);
   INSERT INTO @collections SELECT CollectionId FROM Memberships WHERE PersonId = @person;

   -- The person, their settings and the collections they are in
   SELECT * FROM People WHERE Id = @person;
   SELECT Data FROM PersonSettings WHERE PersonId = @person;
   SELECT c.*, m.Role, m.CreatedAt AS JoinedAt
   FROM Memberships m JOIN Collections c ON c.Id = m.CollectionId
   WHERE m.PersonId = @person;

   -- Everything in those collections: synced records (deleted ones too), and who else is or was in them
   SELECT * FROM Records WHERE CollectionId IN (SELECT Id FROM @collections) ORDER BY CollectionId, Kind, Version;
   SELECT * FROM Memberships WHERE CollectionId IN (SELECT Id FROM @collections);
   SELECT * FROM FormerMembers WHERE CollectionId IN (SELECT Id FROM @collections) OR PersonId = @person;
   SELECT Id, CollectionId, Role, ManagesPeople, CreatedBy, CreatedAt, ExpiresAt, UsedBy, UsedAt, RevokedAt, ForName
   FROM Invites WHERE CollectionId IN (SELECT Id FROM @collections) OR UsedBy = @person;

   -- Share links and public pages
   SELECT * FROM ShareLinks WHERE CollectionId IN (SELECT Id FROM @collections);
   SELECT * FROM PublicPages WHERE CollectionId IN (SELECT Id FROM @collections);

   -- Which photos and files are stored, and where (the blobs themselves are in step 5)
   SELECT * FROM PhotoImages WHERE CollectionId IN (SELECT Id FROM @collections);
   SELECT * FROM StoredFiles WHERE CollectionId IN (SELECT Id FROM @collections);

   -- Notifications, the calendar feed and plant identification
   SELECT Id, PersonId, Endpoint, CreatedAt, LastSentAt FROM PushSubscriptions WHERE PersonId = @person;
   SELECT * FROM NotificationSchedules WHERE PersonId = @person;
   SELECT PersonId, FeedId, CollectionId, DaysJson, CreatedAt, UpdatedAt FROM CalendarFeeds WHERE PersonId = @person;
   SELECT * FROM IdentificationUses WHERE PersonId = @person;

   -- The connector for ChatGPT and Claude
   SELECT * FROM McpGrants WHERE PersonId = @person;
   SELECT * FROM McpReceipts WHERE PersonId = @person;

   -- Only there once the account is deleted: the Clerk id and when
   SELECT * FROM DeletedAccounts WHERE ClerkUserId = @clerk;
   ```

   The queries leave out what is a key rather than the person's data: the hashes and encrypted tokens of invites, the hash and keys of a push subscription, and the hash of a calendar feed's token. `PublicPageNames` only holds hashes of claimed page names with nothing pointing at a person or a collection, so it isn't part of an answer. Only the API can sign in to the database until the admin is a group, see that section.
5. The photos and files are in the storage account's `photos` container, all under a folder named by the collection id:
   - photos: `<collectionId>/<photoId>/<size>`, where size is `full` or `thumb`, and from December 2026 on with `-<random id>` after it, one blob per upload. `BlobName` on `PhotoImages` is the blob each image uses now, and a null `BlobName` means the name without the suffix.
   - attached files (receipts, plant tags, care cards): `<collectionId>/files/<fileId>`, also with `-<random id>` after it for newer uploads, and `BlobName` on `StoredFiles` the same way.

   Give your own account the Storage Blob Data Reader role on the storage account for a while, download each collection's folder with `az storage blob download-batch --auth-mode login --source photos --pattern '<collectionId>/*'`, and remove the role again.
6. Put it all in a ZIP and send it only to the account's own address.
