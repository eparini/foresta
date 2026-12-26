// Azure OpenAI, Document Intelligence e Speech. Si paga solo l'uso, e le chiavi sono disattivate.
param regione string
param regioneSpeech string
param regioneOcr string
param etichette object
param suffisso string
param api string
param worker string
param modelloChat string
param versioneChat string
param capacitaChat int
param modelloVettori string
param versioneVettori string
param capacitaVettori int

var usoOpenAi = '5e0bd9bd-7b93-4f28-af87-19fc36ad61bd' // Cognitive Services OpenAI User
var usoServizi = 'a97b65f3-24c7-4388-baec-2e87135dc908' // Cognitive Services User

resource openAi 'Microsoft.CognitiveServices/accounts@2025-06-01' = {
  name: 'foresta-openai-${suffisso}'
  location: regione
  tags: etichette
  kind: 'OpenAI'
  sku: { name: 'S0' }
  properties: {
    customSubDomainName: 'foresta-openai-${suffisso}'
    disableLocalAuth: true
    publicNetworkAccess: 'Enabled'
  }
}

// Il codice usa come nome del modello quello della distribuzione. DataZoneStandard: elaborazione nella zona dati UE.
resource chat 'Microsoft.CognitiveServices/accounts/deployments@2025-06-01' = {
  parent: openAi
  name: modelloChat
  sku: { name: 'DataZoneStandard', capacity: capacitaChat }
  properties: {
    model: { format: 'OpenAI', name: modelloChat, version: versioneChat }
    versionUpgradeOption: 'OnceCurrentVersionExpired'
  }
}

resource vettori 'Microsoft.CognitiveServices/accounts/deployments@2025-06-01' = {
  parent: openAi
  name: modelloVettori
  dependsOn: [chat] // Una distribuzione per volta.
  sku: { name: 'DataZoneStandard', capacity: capacitaVettori }
  properties: {
    model: { format: 'OpenAI', name: modelloVettori, version: versioneVettori }
    versionUpgradeOption: 'NoAutoUpgrade' // Vettori di versioni diverse non si confrontano.
  }
}

resource ocr 'Microsoft.CognitiveServices/accounts@2025-06-01' = {
  name: 'foresta-ocr-${suffisso}'
  location: regioneOcr
  tags: etichette
  kind: 'FormRecognizer'
  sku: { name: 'S0' }
  properties: {
    customSubDomainName: 'foresta-ocr-${suffisso}'
    disableLocalAuth: true
    publicNetworkAccess: 'Enabled'
  }
}

resource speech 'Microsoft.CognitiveServices/accounts@2025-06-01' = {
  name: 'foresta-speech-${suffisso}'
  location: regioneSpeech
  tags: etichette
  kind: 'SpeechServices'
  sku: { name: 'S0' }
  properties: {
    customSubDomainName: 'foresta-speech-${suffisso}'
    disableLocalAuth: true
    publicNetworkAccess: 'Enabled'
  }
}

resource usoModelli 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for chi in [api, worker]: {
  scope: openAi
  name: guid(openAi.id, chi, usoOpenAi)
  properties: {
    principalId: chi
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', usoOpenAi)
  }
}]

resource usoOcr 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: ocr
  name: guid(ocr.id, worker, usoServizi)
  properties: {
    principalId: worker
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', usoServizi)
  }
}

// La guida della trascrizione rapida chiede "Cognitive Services User". "Speech User" è più ristretto, ma non è documentato
// che la copra.
resource usoSpeech 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: speech
  name: guid(speech.id, worker, usoServizi)
  properties: {
    principalId: worker
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', usoServizi)
  }
}
