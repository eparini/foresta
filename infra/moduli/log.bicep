param regione string
param etichette object
param nome string

@description('Oltre, fino al giorno dopo i log non si raccolgono e non si pagano.')
param tettoGb string

resource log 'Microsoft.OperationalInsights/workspaces@2023-09-01' = {
  name: nome
  location: regione
  tags: etichette
  properties: {
    sku: { name: 'PerGB2018' }
    retentionInDays: 30
    workspaceCapping: { dailyQuotaGb: json(tettoGb) }
    features: { disableLocalAuth: true }
  }
}

output id string = log.id
