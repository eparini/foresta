// Solo l'API legge i segreti. Li scrive deploy.sh, mai un modello Bicep: resterebbero nella cronologia dei deploy.
param regione string
param etichette object
param nome string
param api string
param chiInstalla string

var lettura = '4633458b-17de-408a-b874-0445c86b69e6' // Key Vault Secrets User
var scrittura = 'b86a8fe4-44ce-4948-aee5-eccb2c155cd7' // Key Vault Secrets Officer

resource deposito 'Microsoft.KeyVault/vaults@2023-07-01' = {
  name: nome
  location: regione
  tags: etichette
  properties: {
    tenantId: tenant().tenantId
    sku: { family: 'A', name: 'standard' }
    enableRbacAuthorization: true
    enableSoftDelete: true
    softDeleteRetentionInDays: 7
  }
}

resource apiLegge 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: deposito
  name: guid(deposito.id, api, lettura)
  properties: {
    principalId: api
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', lettura)
  }
}

resource chiInstallaScrive 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: deposito
  name: guid(deposito.id, chiInstalla, scrittura)
  properties: {
    principalId: chiInstalla
    principalType: 'User'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', scrittura)
  }
}

output nome string = deposito.name
