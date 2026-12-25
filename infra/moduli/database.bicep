// Cosmos DB serverless. Contenitori e indici vengono da cosmos.json, generato dal codice (schema/esporta.cs).
param regione string
param etichette object
param nome string
param testoItaliano bool
param lettoriScrittori string[]

var schema = loadJsonContent('../cosmos.json')
var contenitori = concat(schema.contenitori, [testoItaliano ? schema.frammentiTestoItaliano : schema.frammenti])

resource account 'Microsoft.DocumentDB/databaseAccounts@2025-04-15' = {
  name: nome
  location: regione
  tags: etichette
  kind: 'GlobalDocumentDB'
  properties: {
    databaseAccountOfferType: 'Standard'
    locations: [{ locationName: regione, failoverPriority: 0, isZoneRedundant: false }]
    capabilities: [{ name: 'EnableServerless' }]
    // Una revoca vale subito, e il worker vede sempre ciò che l'API ha appena scritto (SPEC 11). Una lettura costa il doppio.
    consistencyPolicy: { defaultConsistencyLevel: 'Strong' }
    backupPolicy: { type: 'Continuous', continuousModeProperties: { tier: 'Continuous7Days' } }
    disableLocalAuth: true
    disableKeyBasedMetadataWriteAccess: true
    minimalTlsVersion: 'Tls12'
  }
}

resource database 'Microsoft.DocumentDB/databaseAccounts/sqlDatabases@2025-04-15' = {
  parent: account
  name: schema.database
  properties: { resource: { id: schema.database } }
}

// Uno per volta: molti insieme vengono rifiutati.
@batchSize(1)
resource creati 'Microsoft.DocumentDB/databaseAccounts/sqlDatabases/containers@2025-04-15' = [for contenitore in contenitori: {
  parent: database
  name: contenitore.id
  properties: { resource: any(contenitore) }
}]

// Cosmos DB Built-in Data Contributor: legge e scrive i dati, non cambia database né contenitori.
resource uso 'Microsoft.DocumentDB/databaseAccounts/sqlRoleAssignments@2025-04-15' = [for chi in lettoriScrittori: {
  parent: account
  name: guid(account.id, chi, 'dati')
  properties: {
    principalId: chi
    roleDefinitionId: '${account.id}/sqlRoleDefinitions/00000000-0000-0000-0000-000000000002'
    scope: account.id
  }
}]
