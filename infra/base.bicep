// Tutto ciò che serve prima delle immagini: dati, AI, segreti, log, identità e permessi. Ripeterlo non tocca i dati.
targetScope = 'resourceGroup'

@description('Regione di dati, container e servizi AI. I modelli lavorano nella zona dati UE.')
param regione string = resourceGroup().location

@description('Regione di Azure Speech, se quella principale non offrisse la trascrizione rapida.')
param regioneSpeech string = regione

@description('Regione di Document Intelligence.')
param regioneOcr string = regione

@description('Identificativo Entra ID di chi lancia il deploy: può scrivere i segreti.')
param chiInstalla string

@description('Indice full-text in italiano: anteprima da attivare a mano sull\'account. Si decide prima della prima installazione.')
param testoItaliano bool = false

param modelloChat string
param versioneChat string
param modelloVettori string
param versioneVettori string

@description('Migliaia di token al minuto. È un limite, non un costo.')
param capacitaChat int
param capacitaVettori int

@description('Tetto giornaliero dei log, in GB.')
param tettoLogGb string = '0.1'

var suffisso = uniqueString(resourceGroup().id)
var etichette = { app: 'foresta' }

module identita 'moduli/identita.bicep' = {
  params: { regione: regione, etichette: etichette }
}

module log 'moduli/log.bicep' = {
  params: { regione: regione, etichette: etichette, nome: 'foresta-log', tettoGb: tettoLogGb }
}

module ambiente 'moduli/ambiente.bicep' = {
  params: { regione: regione, etichette: etichette, nome: 'foresta-ambiente', logId: log.outputs.id }
}

module archivio 'moduli/archivio.bicep' = {
  params: {
    regione: regione
    etichette: etichette
    nome: 'foresta${suffisso}'
    api: identita.outputs.api.principale
    worker: identita.outputs.worker.principale
    job: identita.outputs.job.principale
  }
}

module database 'moduli/database.bicep' = {
  params: {
    regione: regione
    etichette: etichette
    nome: 'foresta-${suffisso}'
    testoItaliano: testoItaliano
    lettoriScrittori: [
      identita.outputs.api.principale
      identita.outputs.worker.principale
      identita.outputs.job.principale
    ]
  }
}

module ai 'moduli/ai.bicep' = {
  params: {
    regione: regione
    regioneSpeech: regioneSpeech
    regioneOcr: regioneOcr
    etichette: etichette
    suffisso: suffisso
    api: identita.outputs.api.principale
    worker: identita.outputs.worker.principale
    modelloChat: modelloChat
    versioneChat: versioneChat
    capacitaChat: capacitaChat
    modelloVettori: modelloVettori
    versioneVettori: versioneVettori
    capacitaVettori: capacitaVettori
  }
}

module segreti 'moduli/segreti.bicep' = {
  params: {
    regione: regione
    etichette: etichette
    nome: 'foresta-${suffisso}'
    api: identita.outputs.api.principale
    chiInstalla: chiInstalla
  }
}

output depositoSegreti string = segreti.outputs.nome
