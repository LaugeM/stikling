using 'main.bicep'

param appDomain = 'stikling.app'
param apiDomain = 'api.stikling.app'
param apiCertificateIssued = true
param shareDomain = 'share.stikling.app'
param shareCertificateIssued = true
param clerkAuthority = 'https://clerk.stikling.app'
// The "Stikling for Android" OAuth application in Clerk. A client id is no secret: the app carries it too
param clerkAndroidClientId = 'TcYGbFJsvYa9VLEW'
param githubRepository = 'LaugeM@46719124/stikling@1377567106'
param apiImage = 'ghcr.io/laugem/stikling-api:main'
param apiMinReplicas = 0
// The public half of the VAPID keys for push notifications. The private half is the vapid-private-key
// secret in the Key Vault. Changing the pair means everyone has to turn notifications on again,
// see docs/ops/hosting.md.
param vapidPublicKey = 'BCSzcrpqLL3Aob9erhGgfZrdgqGXji_5WMR3TvYaU0pNJuI2mKzTYMp4spLXZcCcbQzZ9n0H0GZwun00mwIzOUc'

// Whether the plant facts card also asks Trefle. Needs the trefle-token secret in the Key Vault, see docs/ops/hosting.md
param plantFactsTrefleOn = true

// Plant identification from a photo. Turn it on once the plantnet-api-key secret is in the Key Vault,
// see docs/ops/hosting.md.
param identificationOn = true

// The /mcp connector for ChatGPT and Claude. The number of people allowed. Their Clerk user ids are the
// secrets mcp-allowed-people-0, -1 and so on in the Key Vault, see docs/ops/hosting.md.
param mcpAllowedPeopleCount = 2

// The notification job's own identity. Turn it on once id-stikling-notify has its user in the database,
// see docs/ops/hosting.md.
param notifyOwnIdentity = false

// The Entra group that is the SQL server's admin, instead of the API's identity. Both empty until the
// steps under "Looking at the database" in docs/ops/hosting.md are done.
param sqlAdminGroupName = ''
param sqlAdminGroupId = ''

// In Danish kroner, since that is the subscription's currency. 50 kr. is about $8, so about $100 a year,
// which is what the student credit covers
param monthlyBudget = 50
param budgetStartDate = '2026-09-01'
param budgetEmails = [
  'support@stikling.app'
]
