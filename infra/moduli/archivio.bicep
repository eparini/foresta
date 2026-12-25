// File e coda. I nomi sono quelli di ArchivioBlob e CodaAzure.
param regione string
param etichette object
param nome string
param api string
param worker string
param job string

var ruoli = {
  file: 'ba92f5b4-2d11-453d-a403-e96b0029c9fe' // Storage Blob Data Contributor
  delega: 'db58b8e5-c6ad-4a2a-8342-4190687cbf4a' // Storage Blob Delegator
  coda: '974c5e8b-45b9-4653-ba55-5f855dd0fb88' // Storage Queue Data Contributor
  invio: 'c6a89b2d-59bc-44d0-9896-0f6e12d7b80a' // Storage Queue Data Message Sender
}

resource archivio 'Microsoft.Storage/storageAccounts@2024-01-01' = {
  name: nome
  location: regione
  tags: etichette
  kind: 'StorageV2'
  sku: { name: 'Standard_LRS' }
  properties: {
    accessTier: 'Hot'
    minimumTlsVersion: 'TLS1_2'
    supportsHttpsTrafficOnly: true
    allowBlobPublicAccess: false
    allowSharedKeyAccess: false
    allowCrossTenantReplication: false
    defaultToOAuthAuthentication: true
  }
}

resource file 'Microsoft.Storage/storageAccounts/blobServices@2024-01-01' = {
  parent: archivio
  name: 'default'
  properties: {
    deleteRetentionPolicy: { enabled: true, days: 30 }
    containerDeleteRetentionPolicy: { enabled: true, days: 30 }
  }
}

resource contenitori 'Microsoft.Storage/storageAccounts/blobServices/containers@2024-01-01' = [for contenitore in ['contenuti', 'esportazioni']: {
  parent: file
  name: contenitore
  properties: { publicAccess: 'None' }
}]

// Azure applica le regole una volta al giorno: è la rete di sicurezza, il limite di 2 giorni lo fa rispettare il codice (F-ESP-01).
resource scadenze 'Microsoft.Storage/storageAccounts/managementPolicies@2024-01-01' = {
  parent: archivio
  name: 'default'
  dependsOn: [file]
  properties: {
    policy: {
      rules: [
        {
          name: 'esportazioni-dopo-2-giorni'
          type: 'Lifecycle'
          enabled: true
          definition: {
            filters: { blobTypes: ['blockBlob'], prefixMatch: ['esportazioni/'] }
            actions: { baseBlob: { delete: { daysAfterCreationGreaterThan: 2 } } }
          }
        }
      ]
    }
  }
}

resource servizioCode 'Microsoft.Storage/storageAccounts/queueServices@2024-01-01' = {
  parent: archivio
  name: 'default'
}

resource coda 'Microsoft.Storage/storageAccounts/queueServices/queues@2024-01-01' = {
  parent: servizioCode
  name: 'elaborazione'
}

resource errori 'Microsoft.Storage/storageAccounts/queueServices/queues@2024-01-01' = {
  parent: servizioCode
  name: 'elaborazione-errori'
}

resource usoFile 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for i in range(0, 6): {
  scope: contenitori[i / 3]
  name: guid(contenitori[i / 3].id, [api, worker, job][i % 3], ruoli.file)
  properties: {
    principalId: [api, worker, job][i % 3]
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', ruoli.file)
  }
}]

// Per firmare gli indirizzi di caricamento e lettura senza la chiave dell'account. Vale solo sull'account intero.
resource firma 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: archivio
  name: guid(archivio.id, api, ruoli.delega)
  properties: {
    principalId: api
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', ruoli.delega)
  }
}

resource invio 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for chi in [api, job]: {
  scope: coda
  name: guid(coda.id, chi, ruoli.invio)
  properties: {
    principalId: chi
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', ruoli.invio)
  }
}]

// "Message Processor" non basta: rimandare un messaggio richiede messages/write.
resource lavoro 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: coda
  name: guid(coda.id, worker, ruoli.coda)
  properties: {
    principalId: worker
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', ruoli.coda)
  }
}

resource scarto 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: errori
  name: guid(errori.id, worker, ruoli.invio)
  properties: {
    principalId: worker
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', ruoli.invio)
  }
}
