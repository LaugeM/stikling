// Everything the hosted sync API needs on Azure: a resource group with the API, its storage, a Key
// Vault and the notification job in it, and a budget on the subscription. docs/ops/hosting.md says how to deploy it and in what order.

targetScope = 'subscription'

@description('The Azure region. The Azure for Students subscription only allows a few. Poland Central is used because Sweden Central had no room for a new Container Apps environment.')
param location string = 'polandcentral'

@description('Where the app is served from. The API only accepts sign-ins from here.')
param appDomain string

@description('The API\'s own address. Empty while its DNS records aren\'t set up yet.')
param apiDomain string = ''

@description('False the first time the API\'s domain is added, which asks Azure for the certificate. True from then on, which uses it.')
param apiCertificateIssued bool = false

@description('Where the public pages of share links are shown, like share.stikling.app. It points at the same container app as the API. Empty while its DNS records aren\'t set up yet.')
param shareDomain string = ''

@description('False the first time the share domain is added, which asks Azure for the certificate. True from then on, which uses it.')
param shareCertificateIssued bool = false

@description('The Frontend API URL of the Clerk production instance.')
param clerkAuthority string

@description('The client id of the Android app\'s OAuth application in Clerk. The API only takes the app\'s access tokens when they were issued to it. Empty takes none.')
param clerkAndroidClientId string = ''

@description('The repository whose main branch deploys the API, as GitHub names it in the sign-in token: owner@ownerId/name@repositoryId. The ids keep a new repository with the same name from signing in.')
param githubRepository string

@description('The API\'s container image. The deploy workflow moves it on to each new version after this.')
param apiImage string

@description('The number of copies of the API kept running when nobody uses it. 0 lets it sleep, which is free.')
@minValue(0)
@maxValue(1)
param apiMinReplicas int = 0

@description('The public half of the VAPID keys for push notifications. Empty leaves them off: no job, and the API answers 503. Set it once the private key is in the Key Vault, see docs/ops/hosting.md.')
param vapidPublicKey string = ''

@description('Whether the API asks Trefle for the plant facts card. It needs the trefle-token secret in the Key Vault first, see docs/ops/hosting.md. Off, the card is Wikipedia only.')
param plantFactsTrefleOn bool = false

@description('Turns on plant identification: the API reads the Pl@ntNet key from the Key Vault secret plantnet-api-key. Leave it off until the secret is set, see docs/ops/hosting.md.')
param identificationOn bool = false

@description('How many people may use the /mcp connector. 0 leaves it off. Their Clerk user ids are the Key Vault secrets mcp-allowed-people-0, -1 and so on, which have to be there first, see docs/ops/hosting.md.')
@minValue(0)
@maxValue(10)
param mcpAllowedPeopleCount int = 0

@description('Whether the notification job runs as its own identity, id-stikling-notify. Turn it on once that identity has a user in the database, see docs/ops/hosting.md. Off, the job runs as the API\'s identity.')
param notifyOwnIdentity bool = false

@description('The display name of the Microsoft Entra group that is the SQL server\'s admin. Empty keeps the API\'s identity as the admin. See docs/ops/hosting.md before setting it.')
param sqlAdminGroupName string = ''

@description('The object id of that group.')
param sqlAdminGroupId string = ''

@description('The monthly spending that the budget warns about, in the subscription\'s currency, which is Danish kroner and not dollars.')
param monthlyBudget int

@description('The first day of the month the budget starts in, as yyyy-MM-dd. It can\'t be moved once the budget exists.')
param budgetStartDate string

@description('Who gets the budget\'s warnings.')
param budgetEmails array

resource group 'Microsoft.Resources/resourceGroups@2024-03-01' = {
  name: 'rg-stikling'
  location: location
}

module resources 'resources.bicep' = {
  name: 'stikling-resources'
  scope: group
  params: {
    location: location
    appDomain: appDomain
    apiDomain: apiDomain
    apiCertificateIssued: apiCertificateIssued
    shareDomain: shareDomain
    shareCertificateIssued: shareCertificateIssued
    clerkAuthority: clerkAuthority
    clerkAndroidClientId: clerkAndroidClientId
    githubRepository: githubRepository
    apiImage: apiImage
    apiMinReplicas: apiMinReplicas
    vapidPublicKey: vapidPublicKey
    plantFactsTrefleOn: plantFactsTrefleOn
    identificationOn: identificationOn
    mcpAllowedPeopleCount: mcpAllowedPeopleCount
    notifyOwnIdentity: notifyOwnIdentity
    sqlAdminGroupName: sqlAdminGroupName
    sqlAdminGroupId: sqlAdminGroupId
  }
}

module costStop 'cost-stop.bicep' = {
  name: 'stikling-cost-stop'
  scope: group
  params: {
    location: location
    apiName: resources.outputs.apiName
    jobName: resources.outputs.notifyJobName
    environmentName: resources.outputs.environmentName
    apiIdentityName: resources.outputs.apiIdentityName
    notifyIdentityName: resources.outputs.notifyIdentityName
    emails: budgetEmails
  }
}

// Warns by email, and calls the cost stop in cost-stop.bicep when the month's budget is spent
resource budget 'Microsoft.Consumption/budgets@2023-11-01' = {
  name: 'stikling'
  properties: {
    category: 'Cost'
    amount: monthlyBudget
    timeGrain: 'Monthly'
    timePeriod: {
      startDate: budgetStartDate
    }
    notifications: {
      halfSpent: {
        enabled: true
        operator: 'GreaterThanOrEqualTo'
        threshold: 50
        thresholdType: 'Actual'
        contactEmails: budgetEmails
      }
      // The API stops
      allSpent: {
        enabled: true
        operator: 'GreaterThanOrEqualTo'
        threshold: 100
        thresholdType: 'Actual'
        contactEmails: budgetEmails
        contactGroups: [
          costStop.outputs.stopApiActionGroupId
        ]
      }
      headingOver: {
        enabled: true
        operator: 'GreaterThanOrEqualTo'
        threshold: 100
        thresholdType: 'Forecasted'
        contactEmails: budgetEmails
      }
    }
  }
}

output apiAddress string = resources.outputs.apiAddress
output apiDnsTarget string = resources.outputs.apiDnsTarget
output apiDomainVerificationId string = resources.outputs.apiDomainVerificationId
output shareDnsTarget string = resources.outputs.apiDnsTarget
output shareDomainVerificationId string = resources.outputs.apiDomainVerificationId
output deployClientId string = resources.outputs.deployClientId
output keyVaultName string = resources.outputs.keyVaultName
output sqlServerName string = resources.outputs.sqlServerName
output apiIdentityClientId string = resources.outputs.apiIdentityClientId
output notifyIdentityClientId string = resources.outputs.notifyIdentityClientId
