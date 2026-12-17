// The API, its database and its photo storage, all in one resource group. Nothing here has a
// password: the API reaches the database and storage with its own managed identity, and GitHub
// Actions deploys with another one that trusts the repository's main branch. The secrets, like the
// private key for push notifications, are in the Key Vault and read through the identities. The
// notification job has an identity of its own that can read only the database and that one key.

param location string
param appDomain string
param apiDomain string
param apiCertificateIssued bool
param shareDomain string
param shareCertificateIssued bool
param clerkAuthority string
param clerkAndroidClientId string = ''
param githubRepository string
param apiImage string
param apiMinReplicas int
param vapidPublicKey string
param plantFactsTrefleOn bool = false
param identificationOn bool
param mcpAllowedPeopleCount int = 0
param notifyOwnIdentity bool = false
param sqlAdminGroupName string = ''
param sqlAdminGroupId string = ''

// Storage account and SQL server names are global, so they get a part that is fixed per resource group
var suffix = uniqueString(resourceGroup().id)

// Built-in roles
var storageBlobDataContributor = 'ba92f5b4-2d11-453d-a403-e96b0029c9fe'
var contributor = 'b24988ac-6180-42a0-ab88-20f7382dd24c'
var reader = 'acdd72a7-3385-48ef-bd42-f606fba81ae7'
var managedIdentityOperator = 'f1a07417-d97a-45cb-824c-7a7467783830'
// The built-in role Key Vault Secrets User
var vaultReaderRole = '4633458b-17de-408a-b874-0445c86b69e6'

// Identities

resource apiIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-stikling-api'
  location: location
}

// The notification job's own identity. It may read the vapid-private-key secret and, through a contained user
// made by hand (docs/ops/hosting.md), the database. Nothing else: no storage, no other secrets.
resource notifyIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-stikling-notify'
  location: location
}

resource deployIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-stikling-deploy'
  location: location

  // GitHub Actions signs in as this identity from the main branch, without a stored secret
  resource github 'federatedIdentityCredentials' = {
    name: 'github-main'
    properties: {
      issuer: 'https://token.actions.githubusercontent.com'
      subject: 'repo:${githubRepository}:ref:refs/heads/main'
      audiences: [
        'api://AzureADTokenExchange'
      ]
    }
  }
}

// Photos

resource storage 'Microsoft.Storage/storageAccounts@2023-05-01' = {
  name: 'ststikling${suffix}'
  location: location
  kind: 'StorageV2'
  sku: {
    name: 'Standard_LRS'
  }
  properties: {
    accessTier: 'Hot'
    allowBlobPublicAccess: false
    allowSharedKeyAccess: false
    minimumTlsVersion: 'TLS1_2'
    supportsHttpsTrafficOnly: true
  }

  resource blobs 'blobServices' = {
    name: 'default'
    properties: {
      // A deleted photo is gone straight away, as the privacy page says
      deleteRetentionPolicy: {
        enabled: false
      }
      containerDeleteRetentionPolicy: {
        enabled: false
      }
    }

    resource photos 'containers' = {
      name: 'photos'
    }
  }
}

resource apiCanUseStorage 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(storage.id, apiIdentity.id, storageBlobDataContributor)
  scope: storage
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', storageBlobDataContributor)
    principalId: apiIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// Push notifications

// The secrets, like the private key of the VAPID pair and the invite key, are put in by hand
// (docs/ops/hosting.md), so they never pass through the Bicep, and the API and the notification job
// read them through their identity. The name is kv plus the same part the storage and SQL names use, since "kv-stikling-"
// with it would be longer than the 24 characters a vault name may have.
resource vault 'Microsoft.KeyVault/vaults@2024-11-01' = {
  name: 'kvstikling${suffix}'
  location: location
  properties: {
    tenantId: subscription().tenantId
    sku: {
      family: 'A'
      name: 'standard'
    }
    enableRbacAuthorization: true
    // A deleted vault or secret can be recovered for 90 days and not purged before that, not even by an
    // owner. Once on, this can't be turned off again.
    enablePurgeProtection: true
  }
}

resource apiCanReadSecrets 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(vault.id, apiIdentity.id, vaultReaderRole)
  scope: vault
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', vaultReaderRole)
    principalId: apiIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// Only the one secret the notification job needs, read through its own identity
resource vapidSecret 'Microsoft.KeyVault/vaults/secrets@2024-11-01' existing = if (notificationsOn) {
  parent: vault
  name: 'vapid-private-key'
}

resource notifyCanReadVapidKey 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (notificationsOn) {
  name: guid(vault.id, 'vapid-private-key', notifyIdentity.id, vaultReaderRole)
  scope: vapidSecret
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', vaultReaderRole)
    principalId: notifyIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// Database

resource sql 'Microsoft.Sql/servers@2023-08-01' = {
  name: 'sql-stikling-${suffix}'
  location: location
  properties: {
    minimalTlsVersion: '1.2'
    publicNetworkAccess: 'Enabled'
    // Only Microsoft Entra sign-ins. The admin is the API's identity, which applies its own migrations
    // when it starts, until an Entra group is set as the admin instead (docs/ops/hosting.md). Then the
    // API signs in as a user in the database, and a person in the group can look at it without
    // taking the API offline.
    administrators: empty(sqlAdminGroupId)
      ? {
          administratorType: 'ActiveDirectory'
          azureADOnlyAuthentication: true
          login: apiIdentity.name
          principalType: 'Application'
          sid: apiIdentity.properties.clientId
          tenantId: subscription().tenantId
        }
      : {
          administratorType: 'ActiveDirectory'
          azureADOnlyAuthentication: true
          login: sqlAdminGroupName
          principalType: 'Group'
          sid: sqlAdminGroupId
          tenantId: subscription().tenantId
        }
  }

  // Container Apps on the consumption plan have no fixed address, so the server lets Azure's own
  // services through. Every sign-in still has to be the API's identity.
  resource azure 'firewallRules' = {
    name: 'AllowAllWindowsAzureIps'
    properties: {
      startIpAddress: '0.0.0.0'
      endIpAddress: '0.0.0.0'
    }
  }

  // On the Basic tier, which is always on. The free serverless offer paused after about 20 minutes
  // without use and took close to a minute to wake, so most syncs after a break waited that long.
  // The API woke it on every start, bots included, which used most of the month's free amount in
  // the first four days of October. Basic costs about $5 a month and holds up to 2 GB. A database
  // can't go back to the free offer once it has been on a paid tier.
  resource database 'databases' = {
    name: 'stikling'
    location: location
    sku: {
      name: 'Basic'
      tier: 'Basic'
      capacity: 5
    }
    properties: {
      useFreeLimit: false
      maxSizeBytes: 2147483648
      requestedBackupStorageRedundancy: 'Local'
    }

    // The privacy page says deleted data is gone from the backups after 7 days
    resource backups 'backupShortTermRetentionPolicies' = {
      name: 'default'
      properties: {
        retentionDays: 7
      }
    }
  }
}

// The API

resource logs 'Microsoft.OperationalInsights/workspaces@2023-09-01' = {
  name: 'log-stikling'
  location: location
  properties: {
    sku: {
      name: 'PerGB2018'
    }
    // The privacy page says the API's logs are kept for 30 days
    retentionInDays: 30
    // The first 5 GB a month are free, and the API writes far less than that. The cap keeps a
    // flood of requests from turning into a bill.
    workspaceCapping: {
      dailyQuotaGb: json('0.15')
    }
  }
}

// Every Microsoft.App resource here and in cost-stop.bicep uses the same API version, the first that takes
// environmentMode. Bicep 0.49 has its types, so the properties are checked.
resource environment 'Microsoft.App/managedEnvironments@2026-07-01' = {
  name: 'cae-stikling'
  location: location
  properties: {
    // Left out, Azure makes an "express" environment, which can't have a custom domain. The
    // Consumption profile has the same pricing and free grant.
    environmentMode: 'WorkloadProfiles'
    workloadProfiles: [
      {
        name: 'Consumption'
        workloadProfileType: 'Consumption'
      }
    ]
    appLogsConfiguration: {
      destination: 'log-analytics'
      logAnalyticsConfiguration: {
        customerId: logs.properties.customerId
        sharedKey: logs.listKeys().primarySharedKey
      }
    }
  }
}

var certificateName = 'api-domain'
var shareCertificateName = 'share-domain'

// The certificates are asked for once the domains are on the app, so they can't be referred to by
// symbol from the app without the two depending on each other
var certificateId = '${environment.id}/managedCertificates/${certificateName}'
var shareCertificateId = '${environment.id}/managedCertificates/${shareCertificateName}'

// The app's own domains. The share domain is the same container app under another name, which is
// where the public pages of share links are shown.
var apiDomains = empty(apiDomain)
  ? []
  : [
      {
        name: apiDomain
        bindingType: apiCertificateIssued ? 'SniEnabled' : 'Disabled'
        certificateId: apiCertificateIssued ? certificateId : null
      }
    ]
var shareDomains = empty(shareDomain)
  ? []
  : [
      {
        name: shareDomain
        bindingType: shareCertificateIssued ? 'SniEnabled' : 'Disabled'
        certificateId: shareCertificateIssued ? shareCertificateId : null
      }
    ]

// The notification job runs as its own identity once its database user exists (notifyOwnIdentity), and as
// the API's until then
var jobIdentityId = notifyOwnIdentity ? notifyIdentity.id : apiIdentity.id
var jobClientId = notifyOwnIdentity ? notifyIdentity.properties.clientId : apiIdentity.properties.clientId

// Opening a connection retries for a minute, which covers short drops like Azure's maintenance. {0} is the
// client id of the identity that signs in.
var connectionString = 'Server=tcp:${sql.properties.fullyQualifiedDomainName},1433;Database=${sql::database.name};Authentication=Active Directory Managed Identity;User Id={0};Encrypt=True;Connect Retry Count=6;Connect Retry Interval=10'

// What the API and the notification job both get, each with its own identity. Written once so the two can't drift.
var sharedEnv = [
  {
    name: 'AZURE_TOKEN_CREDENTIALS'
    value: 'ManagedIdentityCredential'
  }
]

// The database, and which identity the storage client and the Key Vault sign in as, so they only try that one
var apiIdentityEnv = [
  {
    name: 'ConnectionStrings__Stikling'
    value: format(connectionString, apiIdentity.properties.clientId)
  }
  {
    name: 'AZURE_CLIENT_ID'
    value: apiIdentity.properties.clientId
  }
]

var jobIdentityEnv = [
  {
    name: 'ConnectionStrings__Stikling'
    value: format(connectionString, jobClientId)
  }
  {
    name: 'AZURE_CLIENT_ID'
    value: jobClientId
  }
]

var apiEnv = [
  {
    name: 'ConnectionStrings__Photos'
    value: storage.properties.primaryEndpoints.blob
  }
  {
    name: 'Clerk__Authority'
    value: clerkAuthority
  }
  {
    // The Android app's sign-in. Its access tokens are only taken when they were issued to this client
    name: 'Clerk__AndroidClientId'
    value: clerkAndroidClientId
  }
  {
    name: 'AppOrigins__0'
    value: 'https://${appDomain}'
  }
  {
    // The address a share link is shown as, and the host the API answers as a share page
    name: 'Share__BaseUrl'
    value: empty(shareDomain) ? '' : 'https://${shareDomain}'
  }
  {
    name: 'Share__Host'
    value: shareDomain
  }
]

// The key invite tokens are encrypted with. Unlike the secrets below it is always there, since the API
// doesn't start without it. It is put in the vault by hand before the first deploy that has this, see
// docs/ops/hosting.md, and must never change while there are open invites.
var inviteEnv = [
  {
    name: 'Invites__TokenKey'
    secretRef: 'invite-token-key'
  }
]

var inviteSecrets = [
  {
    name: 'invite-token-key'
    keyVaultUrl: '${vault.properties.vaultUri}secrets/invite-token-key'
    identity: apiIdentity.id
  }
]

// Push notifications are off until the public key is set, which is after the private one is in the vault
var notificationsOn = !empty(vapidPublicKey)

var notificationEnv = notificationsOn
  ? [
      {
        name: 'Notifications__VapidPublicKey'
        value: vapidPublicKey
      }
      {
        name: 'Notifications__VapidPrivateKey'
        secretRef: 'vapid-private-key'
      }
      {
        name: 'Notifications__Subject'
        value: 'mailto:support@stikling.app'
      }
    ]
  : []

var notificationSecrets = notificationsOn
  ? [
      {
        name: 'vapid-private-key'
        keyVaultUrl: '${vault.properties.vaultUri}secrets/vapid-private-key'
        identity: apiIdentity.id
      }
    ]
  : []

var jobNotificationSecrets = notificationsOn
  ? [
      {
        name: 'vapid-private-key'
        keyVaultUrl: '${vault.properties.vaultUri}secrets/vapid-private-key'
        identity: jobIdentityId
      }
    ]
  : []

// The plant facts card asks Trefle too once its token is in the vault. Without it the card is Wikipedia only.
var plantFactsEnv = plantFactsTrefleOn
  ? [
      {
        name: 'PlantFacts__TrefleToken'
        secretRef: 'trefle-token'
      }
    ]
  : []

var plantFactsSecrets = plantFactsTrefleOn
  ? [
      {
        name: 'trefle-token'
        keyVaultUrl: '${vault.properties.vaultUri}secrets/trefle-token'
        identity: apiIdentity.id
      }
    ]
  : []

// Plant identification is off until the Pl@ntNet key is in the vault. Only the API reads it, not the job
var identificationEnv = identificationOn
  ? [
      {
        name: 'Identification__PlantNetApiKey'
        secretRef: 'plantnet-api-key'
      }
    ]
  : []

var identificationSecrets = identificationOn
  ? [
      {
        name: 'plantnet-api-key'
        keyVaultUrl: '${vault.properties.vaultUri}secrets/plantnet-api-key'
        identity: apiIdentity.id
      }
    ]
  : []

// The /mcp connector is off until a person is allowed. The Clerk user ids of the allowed people are the
// secrets mcp-allowed-people-0, -1 and so on in the vault, put in by hand, so they are never in the repository
// or in a deploy command. Only the API reads them.
var mcpPeopleEnv = [for i in range(0, mcpAllowedPeopleCount): {
  name: 'Mcp__AllowedPeople__${i}'
  secretRef: 'mcp-allowed-people-${i}'
}]

var mcpEnv = mcpAllowedPeopleCount > 0
  ? concat(
      [
        {
          name: 'Mcp__Enabled'
          value: 'true'
        }
      ],
      mcpPeopleEnv
    )
  : []

var mcpSecrets = [for i in range(0, mcpAllowedPeopleCount): {
  name: 'mcp-allowed-people-${i}'
  // The vault's address, worked out from its name, since a loop can't use the vault's properties
  keyVaultUrl: 'https://${vault.name}${az.environment().suffixes.keyvaultDns}/secrets/mcp-allowed-people-${i}'
  identity: apiIdentity.id
}]

resource api 'Microsoft.App/containerApps@2026-07-01' = {
  name: 'stikling-api'
  location: location
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: {
      '${apiIdentity.id}': {}
    }
  }
  properties: {
    managedEnvironmentId: environment.id
    workloadProfileName: 'Consumption'
    configuration: {
      activeRevisionsMode: 'Single'
      secrets: concat(inviteSecrets, notificationSecrets, plantFactsSecrets, identificationSecrets, mcpSecrets)
      ingress: {
        external: true
        targetPort: 8080
        allowInsecure: false
        customDomains: concat(apiDomains, shareDomains)
      }
    }
    template: {
      containers: [
        {
          name: 'api'
          image: apiImage
          resources: {
            cpu: json('0.25')
            memory: '0.5Gi'
          }
          env: concat(sharedEnv, apiIdentityEnv, apiEnv, inviteEnv, notificationEnv, plantFactsEnv, identificationEnv, mcpEnv)
          // Startup and liveness ask /health/live, which only says the process answers, so a database that
          // is away for a moment doesn't restart the API. Readiness asks /health, which also asks the
          // database, so a copy that can't reach it gets no requests. Startup allows about 3 minutes, since
          // the API applies its migrations and waits for the database before it listens.
          probes: [
            {
              type: 'Startup'
              httpGet: {
                path: '/health/live'
                port: 8080
              }
              initialDelaySeconds: 5
              periodSeconds: 15
              timeoutSeconds: 5
              failureThreshold: 10
            }
            {
              type: 'Liveness'
              httpGet: {
                path: '/health/live'
                port: 8080
              }
              periodSeconds: 30
              timeoutSeconds: 5
              failureThreshold: 3
            }
            {
              type: 'Readiness'
              httpGet: {
                path: '/health'
                port: 8080
              }
              periodSeconds: 15
              timeoutSeconds: 10
              failureThreshold: 3
            }
          ]
        }
      ]
      scale: {
        minReplicas: apiMinReplicas
        // One copy is plenty, and it keeps the database migrations on start to one at a time
        maxReplicas: 1
      }
    }
  }
  dependsOn: [
    apiCanUseStorage
    apiCanReadSecrets
  ]
}

// Sends the daily notifications. The same image as the API, started every 15 minutes with an
// argument that makes it send what is due and exit. It only exists once notifications are on.
resource notifyJob 'Microsoft.App/jobs@2026-07-01' = if (notificationsOn) {
  name: 'stikling-notify'
  location: location
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: {
      '${jobIdentityId}': {}
    }
  }
  properties: {
    environmentId: environment.id
    workloadProfileName: 'Consumption'
    configuration: {
      triggerType: 'Schedule'
      replicaTimeout: 300
      replicaRetryLimit: 0
      scheduleTriggerConfig: {
        cronExpression: '*/15 * * * *'
        parallelism: 1
        replicaCompletionCount: 1
      }
      secrets: jobNotificationSecrets
    }
    template: {
      containers: [
        {
          name: 'notify'
          image: apiImage
          // The image's entrypoint is dotnet Stikling.Api.dll, so this runs it with send-notifications
          args: [
            'send-notifications'
          ]
          resources: {
            cpu: json('0.25')
            memory: '0.5Gi'
          }
          env: concat(sharedEnv, jobIdentityEnv, notificationEnv)
        }
      ]
    }
  }
  dependsOn: [
    apiCanReadSecrets
    notifyCanReadVapidKey
  ]
}

resource certificate 'Microsoft.App/managedEnvironments/managedCertificates@2026-07-01' = if (!empty(apiDomain)) {
  parent: environment
  name: certificateName
  location: location
  properties: {
    subjectName: apiDomain
    domainControlValidation: 'CNAME'
  }
  dependsOn: [
    api
  ]
}

resource shareCertificate 'Microsoft.App/managedEnvironments/managedCertificates@2026-07-01' = if (!empty(shareDomain)) {
  parent: environment
  name: shareCertificateName
  location: location
  properties: {
    subjectName: shareDomain
    domainControlValidation: 'CNAME'
  }
  dependsOn: [
    api
  ]
}

// The deploy workflow may change the API's container app and nothing outside it. Updating the app
// also means joining it to its environment and handing it its identity again, so it may do those two.
resource deployCanUpdateApi 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(api.id, deployIdentity.id, contributor)
  scope: api
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', contributor)
    principalId: deployIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// The same for the notification job, which the workflow moves to each new image after the API
resource deployCanUpdateJob 'Microsoft.Authorization/roleAssignments@2022-04-01' = if (notificationsOn) {
  name: guid(resourceGroup().id, 'stikling-notify', deployIdentity.id, contributor)
  scope: notifyJob
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', contributor)
    principalId: deployIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

resource deployCanJoinEnvironment 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(environment.id, deployIdentity.id, contributor)
  scope: environment
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', contributor)
    principalId: deployIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

resource deployCanAssignApiIdentity 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(apiIdentity.id, deployIdentity.id, managedIdentityOperator)
  scope: apiIdentity
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', managedIdentityOperator)
    principalId: deployIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

// The workflow hands the notification job its identity again when it moves it to a new image
resource deployCanAssignNotifyIdentity 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(notifyIdentity.id, deployIdentity.id, managedIdentityOperator)
  scope: notifyIdentity
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', managedIdentityOperator)
    principalId: deployIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

resource deployCanReadGroup 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(resourceGroup().id, deployIdentity.id, reader)
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', reader)
    principalId: deployIdentity.properties.principalId
    principalType: 'ServicePrincipal'
  }
}

output apiAddress string = empty(apiDomain) ? 'https://${api.properties.configuration.ingress.fqdn}' : 'https://${apiDomain}'
output apiDnsTarget string = api.properties.configuration.ingress.fqdn
output apiDomainVerificationId string = api.properties.customDomainVerificationId
output deployClientId string = deployIdentity.properties.clientId
output apiName string = api.name
output apiIdentityName string = apiIdentity.name
output notifyIdentityName string = notifyIdentity.name
output environmentName string = environment.name
output keyVaultName string = vault.name
output sqlServerName string = sql.name
output apiIdentityClientId string = apiIdentity.properties.clientId
output notifyIdentityClientId string = notifyIdentity.properties.clientId
output notifyJobName string = notificationsOn ? notifyJob.name : ''
