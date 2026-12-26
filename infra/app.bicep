// API, worker e job, dopo che immagini e segreti sono pronti. Le variabili sono quelle lette da backend/src.
targetScope = 'resourceGroup'

param regione string = resourceGroup().location

@description('Immagini con impronta: registro/nome@sha256:…')
param immagineApi string
param immagineWorker string
param immagineJob string

@description('Commit da cui vengono: deploy.sh lo rilegge per non tornare mai indietro.')
param commit string

@description('Quante email possono creare un nucleo: sono nei segreti email-creatore-0, 1, …')
param numeroCreatori int
param testoItaliano bool = false
param modelloChat string
param modelloVettori string

@description('Euro per milione di token, per mille pagine e per ora di audio. Servono al tetto di spesa: meglio per eccesso.')
// Listino https://prices.azure.com, italynorth, IVA esclusa, 25 dicembre 2026. Vanno rivisti se cambiano modelli, regione o listino.
param prezzi { chatIngresso: string, chatUscita: string, vettori: string, millePagine: string, oraAudio: string } = {
  chatIngresso: '0.26'
  chatUscita: '2.01'
  vettori: '0.14'
  millePagine: '1.37'
  oraAudio: '0.92'
}

@description('Tetto di spesa AI al giorno per nucleo. API e worker devono avere lo stesso valore.')
param tettoGiornalieroCentesimi int = 200

@description('0: la prima richiesta dopo una pausa aspetta l\'avvio. 1: sempre pronta, ma si paga.')
@allowed([0, 1])
param apiSempreAccesa int = 0

@description('Vuoto finché Firebase non è configurato: il worker parte senza inviare notifiche.')
param firebase { progetto: string, risorsa: string, provider: string, account: string }?

var suffisso = uniqueString(resourceGroup().id)
var etichette = { app: 'foresta', commit: commit }

resource ambiente 'Microsoft.App/managedEnvironments@2025-01-01' existing = { name: 'foresta-ambiente' }
resource archivio 'Microsoft.Storage/storageAccounts@2024-01-01' existing = { name: 'foresta${suffisso}' }
resource database 'Microsoft.DocumentDB/databaseAccounts@2025-04-15' existing = { name: 'foresta-${suffisso}' }
resource segreti 'Microsoft.KeyVault/vaults@2023-07-01' existing = { name: 'foresta-${suffisso}' }
resource openAi 'Microsoft.CognitiveServices/accounts@2025-06-01' existing = { name: 'foresta-openai-${suffisso}' }
resource ocr 'Microsoft.CognitiveServices/accounts@2025-06-01' existing = { name: 'foresta-ocr-${suffisso}' }
resource speech 'Microsoft.CognitiveServices/accounts@2025-06-01' existing = { name: 'foresta-speech-${suffisso}' }
resource identitaApi 'Microsoft.ManagedIdentity/userAssignedIdentities@2024-11-30' existing = { name: 'foresta-api' }
resource identitaWorker 'Microsoft.ManagedIdentity/userAssignedIdentities@2024-11-30' existing = { name: 'foresta-worker' }
resource identitaJob 'Microsoft.ManagedIdentity/userAssignedIdentities@2024-11-30' existing = { name: 'foresta-job' }

var comuni = [
  { name: 'DOTNET_ENVIRONMENT', value: 'Production' }
  { name: 'Logging__LogLevel__Default', value: 'Information' }
  { name: 'Logging__LogLevel__Microsoft', value: 'Warning' }
  { name: 'Cosmos__Endpoint', value: database.properties.documentEndpoint }
  { name: 'Cosmos__TestoItaliano', value: testoItaliano ? 'true' : 'false' }
  { name: 'File__Endpoint', value: archivio.properties.primaryEndpoints.blob }
  { name: 'Code__Endpoint', value: archivio.properties.primaryEndpoints.queue }
  { name: 'Ai__Fornitore', value: 'azure' }
  { name: 'Ai__Embedding__Distribuzione', value: modelloVettori }
]
var modelli = [
  // Il codice accetta solo indirizzi *.azure.com senza percorso.
  { name: 'Ai__OpenAi__Endpoint', value: 'https://${openAi.properties.customSubDomainName}.openai.azure.com/' }
  { name: 'Ai__Embedding__PrezzoIngresso', value: prezzi.vettori }
  { name: 'Elaborazione__TettoGiornalieroCentesimi', value: string(tettoGiornalieroCentesimi) }
]
var ruoliWorker = flatten(map(['Estrazione', 'Visione'], ruolo => [
  { name: 'Ai__${ruolo}__Distribuzione', value: modelloChat }
  { name: 'Ai__${ruolo}__PrezzoIngresso', value: prezzi.chatIngresso }
  { name: 'Ai__${ruolo}__PrezzoUscita', value: prezzi.chatUscita }
]))
var notifiche = firebase == null
  ? [{ name: 'Notifiche__Fornitore', value: 'nessuno' }]
  : [
      { name: 'Notifiche__Fornitore', value: 'firebase' }
      { name: 'Notifiche__Firebase__Progetto', value: firebase!.progetto }
      { name: 'Notifiche__Firebase__Risorsa', value: firebase!.risorsa }
      { name: 'Notifiche__Firebase__Provider', value: firebase!.provider }
      { name: 'Notifiche__Firebase__Account', value: firebase!.account }
    ]
var salute = { path: '/v1/salute', port: 8080 }

resource api 'Microsoft.App/containerApps@2025-01-01' = {
  name: 'foresta-api'
  location: regione
  tags: etichette
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${identitaApi.id}': {} } }
  properties: {
    environmentId: ambiente.id
    workloadProfileName: 'Consumption'
    configuration: {
      activeRevisionsMode: 'Single'
      ingress: { external: true, targetPort: 8080, transport: 'auto', allowInsecure: false }
      secrets: concat(
        [{ name: 'chiave-sessioni', keyVaultUrl: '${segreti.properties.vaultUri}secrets/chiave-sessioni', identity: identitaApi.id }],
        map(range(0, numeroCreatori), i => {
          name: 'email-creatore-${i}'
          keyVaultUrl: '${segreti.properties.vaultUri}secrets/email-creatore-${i}'
          identity: identitaApi.id
        })
      )
    }
    template: {
      terminationGracePeriodSeconds: 60 // Il codice ne usa fino a 28 per finire le risposte in corso.
      containers: [
        {
          name: 'api'
          image: immagineApi
          resources: { cpu: json('0.5'), memory: '1Gi' }
          env: concat(comuni, modelli, [
            { name: 'AZURE_CLIENT_ID', value: identitaApi.properties.clientId }
            { name: 'Foresta__ChiaveSessioni', secretRef: 'chiave-sessioni' }
            { name: 'Ai__Chat__Distribuzione', value: modelloChat }
            { name: 'Ai__Chat__PrezzoIngresso', value: prezzi.chatIngresso }
            { name: 'Ai__Chat__PrezzoUscita', value: prezzi.chatUscita }
          ], map(range(0, numeroCreatori), i => { name: 'Foresta__EmailCreatori__${i}', secretRef: 'email-creatore-${i}' }))
          probes: [
            { type: 'Startup', httpGet: salute, periodSeconds: 2, failureThreshold: 30 }
            { type: 'Readiness', httpGet: salute, periodSeconds: 10 }
            { type: 'Liveness', httpGet: salute, periodSeconds: 30 }
          ]
        }
      ]
      // Mai più di una: i limiti di richieste e le risposte della chat in corso stanno nella memoria del processo.
      scale: { minReplicas: apiSempreAccesa, maxReplicas: 1, rules: [{ name: 'http', http: { metadata: { concurrentRequests: '50' } } }] }
    }
  }
}

resource worker 'Microsoft.App/containerApps@2025-01-01' = {
  name: 'foresta-worker'
  location: regione
  tags: etichette
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${identitaWorker.id}': {} } }
  properties: {
    environmentId: ambiente.id
    workloadProfileName: 'Consumption'
    configuration: { activeRevisionsMode: 'Single' }
    template: {
      terminationGracePeriodSeconds: 60
      containers: [
        {
          name: 'worker'
          image: immagineWorker
          // Due file insieme, ognuno letto da un processo che può arrivare a 768 MB.
          resources: { cpu: json('1.0'), memory: '2Gi' }
          env: concat(comuni, modelli, ruoliWorker, notifiche, [
            { name: 'AZURE_CLIENT_ID', value: identitaWorker.properties.clientId }
            { name: 'Ai__Ocr__Endpoint', value: 'https://${ocr.properties.customSubDomainName}.cognitiveservices.azure.com/' }
            { name: 'Ai__Ocr__PrezzoMillePagine', value: prezzi.millePagine }
            { name: 'Ai__Trascrizione__Endpoint', value: 'https://${speech.properties.customSubDomainName}.cognitiveservices.azure.com/' }
            { name: 'Ai__Trascrizione__PrezzoOra', value: prezzi.oraAudio }
          ])
        }
      ]
      scale: {
        minReplicas: 0
        maxReplicas: 1
        pollingInterval: 15
        // Quanto resta acceso a coda vuota: più documenti di seguito pagano un avvio solo. È il valore predefinito.
        cooldownPeriod: 300
        rules: [
          {
            name: 'coda'
            custom: {
              type: 'azure-queue'
              identity: identitaWorker.id
              metadata: {
                accountName: archivio.name
                queueName: 'elaborazione'
                queueLength: '5'
                // Un messaggio in lavorazione è nascosto, e un'esportazione dura fino a 30 minuti: va contato anche lui, o il
                // worker si spegne mentre lavora. I rinvii lunghi non stanno in coda: li riaccoda il job, e il worker si spegne.
                queueLengthStrategy: 'all'
              }
            }
          }
        ]
      }
    }
  }
}

resource job 'Microsoft.App/jobs@2025-01-01' = {
  name: 'foresta-job'
  location: regione
  tags: etichette
  identity: { type: 'UserAssigned', userAssignedIdentities: { '${identitaJob.id}': {} } }
  properties: {
    environmentId: ambiente.id
    workloadProfileName: 'Consumption'
    configuration: {
      triggerType: 'Schedule'
      scheduleTriggerConfig: { cronExpression: '0 * * * *', parallelism: 1, replicaCompletionCount: 1 }
      replicaTimeout: 1800
      replicaRetryLimit: 1
    }
    template: {
      containers: [
        {
          name: 'job'
          image: immagineJob
          resources: { cpu: json('0.5'), memory: '1Gi' }
          env: concat(comuni, [{ name: 'AZURE_CLIENT_ID', value: identitaJob.properties.clientId }])
        }
      ]
    }
  }
}

output indirizzo string = 'https://${api.properties.configuration.ingress.fqdn}'
