// Una identità per programma: ognuno ha solo i permessi che usa.
param regione string
param etichette object

resource api 'Microsoft.ManagedIdentity/userAssignedIdentities@2024-11-30' = {
  name: 'foresta-api'
  location: regione
  tags: etichette
}

resource worker 'Microsoft.ManagedIdentity/userAssignedIdentities@2024-11-30' = {
  name: 'foresta-worker'
  location: regione
  tags: etichette
}

resource job 'Microsoft.ManagedIdentity/userAssignedIdentities@2024-11-30' = {
  name: 'foresta-job'
  location: regione
  tags: etichette
}

output api object = { principale: api.properties.principalId }
output worker object = { principale: worker.properties.principalId }
output job object = { principale: job.properties.principalId }
