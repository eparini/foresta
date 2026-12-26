// Container Apps a consumo. I log passano da Azure Monitor, che non chiede la chiave dell'area di lavoro.
param regione string
param etichette object
param nome string
param logId string

resource ambiente 'Microsoft.App/managedEnvironments@2025-01-01' = {
  name: nome
  location: regione
  tags: etichette
  properties: {
    appLogsConfiguration: { destination: 'azure-monitor' }
    workloadProfiles: [{ name: 'Consumption', workloadProfileType: 'Consumption' }]
    zoneRedundant: false
  }
}

resource raccolta 'Microsoft.Insights/diagnosticSettings@2021-05-01-preview' = {
  name: 'log'
  scope: ambiente
  properties: {
    workspaceId: logId
    logs: [
      { category: 'ContainerAppConsoleLogs', enabled: true }
      { category: 'ContainerAppSystemLogs', enabled: true }
    ]
  }
}
