// Avvisa per email, non ferma la spesa. Si crea a parte: la data di inizio deve cadere nel mese in corso.
targetScope = 'resourceGroup'

@description('Al mese, nella valuta di fatturazione della sottoscrizione.')
param importo int
param email string[]

@description('Primo giorno del mese in corso, YYYY-MM-01.')
param inizio string

resource budget 'Microsoft.Consumption/budgets@2024-08-01' = {
  name: 'foresta'
  properties: {
    category: 'Cost'
    amount: importo
    timeGrain: 'Monthly'
    timePeriod: { startDate: inizio }
    notifications: {
      ottantaPerCento: { enabled: true, operator: 'GreaterThanOrEqualTo', threshold: 80, thresholdType: 'Actual', contactEmails: email, locale: 'it-it' }
      raggiunto: { enabled: true, operator: 'GreaterThanOrEqualTo', threshold: 100, thresholdType: 'Actual', contactEmails: email, locale: 'it-it' }
      previsto: { enabled: true, operator: 'GreaterThanOrEqualTo', threshold: 100, thresholdType: 'Forecasted', contactEmails: email, locale: 'it-it' }
    }
  }
}
