# Passaggi manuali per installare Foresta

Si fanno una volta sola, in quest'ordine. Il resto lo fa `./deploy.sh`. Nessun segreto va nel repository, che è pubblico.

`./deploy.sh --prova` mostra tutti i passi senza chiamare Azure né pubblicare niente: si può lanciare quando si vuole.

## 1. Programmi sul computer

| Programma | Dove si trova | Controllo |
|---|---|---|
| Git (su Windows installa anche Git Bash) | https://git-scm.com | `git --version` |
| Docker Desktop, acceso | https://www.docker.com | `docker info` |
| Azure CLI | https://learn.microsoft.com/cli/azure/install-azure-cli | `az version` |
| JDK 17 (Temurin) | https://adoptium.net | `java -version` |
| Android Studio, che porta l'SDK Android | https://developer.android.com/studio | cartella `Android/Sdk` |

Su Windows tutti i comandi di questa pagina si scrivono in **Git Bash**.

Scaricare il progetto ed entrare nella sua cartella: tutti i comandi si lanciano da lì.

```
git clone <indirizzo del repository, dal pulsante Code su GitHub>
cd foresta
```

Serve il repository intero: lo ZIP di GitHub non basta, perché `deploy.sh` legge la versione dalla storia di Git.

## 2. Azure

1. Creare una sottoscrizione a consumo su https://azure.microsoft.com. Serve una carta di credito.
2. Entrare: `az login`.
3. Leggere l'identificativo della sottoscrizione: `az account show --query id`.
4. Se ce n'è più di una, scegliere quella giusta: `az account set --subscription <identificativo>`.

L'account deve essere **Owner** della sottoscrizione: chi la crea lo è già. Se ha solo Contributor, il deploy si ferma prima di creare qualcosa.

**Sottoscrizione appena creata.** Due limiti di Azure:

- **Budget:** può volerci fino a 48 ore prima di poterlo creare. `deploy.sh` installa il resto, avvisa, e lo ripete nel riepilogo. Dopo due giorni va rilanciato: finché il budget non c'è, nessuna email avvisa della spesa. Se dopo 48 ore l'avviso si ripete, quel tipo di sottoscrizione può non essere supportato: la spesa va controllata nel portale.
- **Modelli AI:** la prova gratuita può non avere quota per i modelli. Se il deploy si ferma per la quota, passare a una sottoscrizione a consumo o chiederla nel portale.

## 3. GitHub, per le immagini del server

1. Su https://github.com/settings/tokens creare un token *classic* con il solo permesso `write:packages` e una scadenza breve.
2. Entrare: `docker login ghcr.io -u <nome utente GitHub>`, e incollare il token come password.
3. La prima volta `deploy.sh` si ferma dopo aver pubblicato le tre immagini, perché GitHub le crea private. Stampa tre indirizzi: in ognuno scegliere *Change visibility*, *Public*. Poi rilanciare `./deploy.sh`.

Le immagini sono visibili a tutti. Prima di pubblicarle `deploy.sh` controlla che non contengano segreti né i tuoi indirizzi.

## 4. Accesso con Google

Tutto nel progetto Google Cloud `foresta-ab7dd`, su https://console.cloud.google.com.

Prima la schermata di consenso, cioè ciò che Google mostra a chi entra. In **Google Auth Platform**:

1. *Branding*: nome `Foresta` ed email di assistenza.
2. *Audience*: tipo *External*. L'app chiede solo nome, email e profilo, quindi per Google non servono verifiche né un elenco di utenti di prova. Se a qualcuno compare *Accesso bloccato*, aggiungere il suo account in *Test users* o scegliere *Publish app*.
3. *Data access*: nessun permesso da aggiungere.

Poi due client OAuth, in *Clients*:

| Tipo | A cosa serve | Dove si usa |
|---|---|---|
| Applicazione web | Destinatario (`aud`) del token | `Google:ClientId` in `backend/src/Foresta.Api/appsettings.json` e `foresta.googleServerClientId` in `android/gradle.properties` |
| Android | Autorizza l'APK, riconosciuto da pacchetto e SHA-1 | Solo nella console Google: non va copiato nel codice |

Il client secret non serve: il backend verifica solo il token di identità.

Il client Android si crea con pacchetto `app.foresta.famiglia` e SHA-1 della chiave che firma l'APK. Ogni chiave ha bisogno del suo client: una per ogni computer di sviluppo e una per il rilascio (punto 5).

SHA-1 della chiave di debug del computer in uso:

```
keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android
```

## 5. Chiave di firma per il rilascio

Da creare una volta, **fuori dalla cartella del progetto**:

```
keytool -genkeypair -v -keystore ~/foresta-firma.jks -storetype PKCS12 -alias foresta -keyalg RSA -keysize 4096 -validity 10000
```

Chiede una password e qualche dato, che può restare vuoto. Poi:

1. Copiare il file `foresta-firma.jks` in un secondo posto sicuro, e la password in un gestore di password. **Se si perdono, l'app installata non si può più aggiornare.**
2. Leggere lo SHA-1: `keytool -list -v -keystore ~/foresta-firma.jks -alias foresta`.
3. Con quello SHA-1 creare il client OAuth Android di rilascio (punto 4). Senza, l'accesso con Google non funziona nell'app installata.

`deploy.sh` chiede la password ogni volta e non la salva.

## 6. Configurazione

```
cp infra/.env.example infra/.env
```

Compilare `infra/.env`: Git lo ignora. Le voci necessarie sono sottoscrizione, email di chi può creare la famiglia, email per gli avvisi di spesa e percorso della chiave di firma (su Windows, per esempio, `C:/Users/nome/foresta-firma.jks`). Le voci di Firebase restano vuote fino al punto 8.

| Scelta | Effetto |
|---|---|
| `API_SEMPRE_ACCESA=0` | A riposo l'API si spegne: non costa, ma la prima richiesta dopo una pausa aspetta qualche secondo |
| `API_SEMPRE_ACCESA=1` | Risponde sempre subito; circa 13 € al mese in più |
| `GRUPPO=foresta` | Nome del gruppo di risorse su Azure. Questa pagina usa `foresta`: se lo si cambia, va cambiato anche nei comandi del punto 8 e nella frase per eliminare |
| `REGIONE_SPEECH`, `REGIONE_OCR` | Vuote: tutto sta in `REGIONE`. Si compilano solo se `deploy.sh` dice che un servizio lì manca |
| `TESTO_ITALIANO=false` | Da lasciare così. La ricerca per parole in italiano di Cosmos DB è in anteprima, va attivata nel portale sull'account già creato, ed è da provare |
| `BUDGET_MENSILE` | Manda un'email all'80% e al 100% della cifra. **Non ferma la spesa** |

## 7. Prima installazione

```
./deploy.sh
```

Mostra che cosa creerà e chiede di scrivere `SI`. Se si ferma, dice perché: risolto il problema si rilancia, e riprende. Alla fine stampa l'indirizzo dell'API e il percorso dell'APK da copiare sui telefoni.

Le righe con `!` in fondo al riepilogo dicono che cosa resta da sistemare. Se il job orario non finisce bene, l'APK e il riepilogo ci sono lo stesso, ma il comando esce con 2: può essere una sola voce non riuscita, che il job riprende da solo, o un permesso che manca. Il comando per leggere il perché è nell'avviso.

## 8. Notifiche con Firebase

Senza questo punto tutto funziona, tranne le notifiche sul telefono. Si fa **dopo** la prima installazione, perché serve l'identità del worker. Il server invia senza chiavi: Google si fida di quell'identità (Workload Identity Federation).

### 8.1 L'app

Progetto Firebase `foresta-ab7dd`, app Android `app.foresta.famiglia`. Dalle impostazioni del progetto scaricare `google-services.json` e metterlo in `android/app/`. È escluso da Git.

### 8.2 Azure: l'applicazione a cui si rivolge il worker

In Git Bash (`GRUPPO` è quello di `infra/.env`):

```
GRUPPO=foresta
APP=$(az ad app create --display-name foresta-firebase --sign-in-audience AzureADMyOrg --query appId -o tsv | tr -d '\r')
az ad app update --id "$APP" --identifier-uris "api://$APP"
az ad sp create --id "$APP"
echo "FIREBASE_RISORSA=api://$APP"
echo "WORKER=$(az identity show -g "$GRUPPO" -n foresta-worker --query principalId -o tsv)"
echo "TENANT=$(az account show --query tenantId -o tsv)"
```

Tenere da parte le tre righe stampate.

### 8.3 Google: fidarsi di quell'identità

Aprire https://console.cloud.google.com, scegliere il progetto `foresta-ab7dd` e poi **Cloud Shell**, l'icona `>_` in alto. Scrivere le prime tre righe con i valori del passo precedente, poi incollare il resto:

```
WORKER=…
TENANT=…
RISORSA=api://…

PROGETTO=foresta-ab7dd
NUMERO=$(gcloud projects describe $PROGETTO --format='value(projectNumber)')
ACCOUNT=foresta-notifiche@$PROGETTO.iam.gserviceaccount.com

gcloud services enable iam.googleapis.com cloudresourcemanager.googleapis.com iamcredentials.googleapis.com sts.googleapis.com fcm.googleapis.com --project $PROGETTO
gcloud iam service-accounts create foresta-notifiche --project $PROGETTO --display-name "Foresta, invio notifiche"
gcloud projects add-iam-policy-binding $PROGETTO --member "serviceAccount:$ACCOUNT" --role roles/firebasecloudmessaging.admin --condition None
gcloud iam workload-identity-pools create azure --project $PROGETTO --location global --display-name Azure
gcloud iam workload-identity-pools providers create-oidc entra --project $PROGETTO --location global --workload-identity-pool azure \
  --issuer-uri "https://sts.windows.net/$TENANT/" --allowed-audiences "$RISORSA" \
  --attribute-mapping "google.subject=assertion.sub" --attribute-condition "assertion.sub == '$WORKER'"
gcloud iam service-accounts add-iam-policy-binding $ACCOUNT --project $PROGETTO --role roles/iam.workloadIdentityUser \
  --member "principal://iam.googleapis.com/projects/$NUMERO/locations/global/workloadIdentityPools/azure/subject/$WORKER"

echo "FIREBASE_PROGETTO=$PROGETTO"
echo "FIREBASE_RISORSA=$RISORSA"
echo "FIREBASE_PROVIDER=//iam.googleapis.com/projects/$NUMERO/locations/global/workloadIdentityPools/azure/providers/entra"
echo "FIREBASE_ACCOUNT=$ACCOUNT"
```

Copiare le ultime quattro righe in `infra/.env` e rilanciare `./deploy.sh`. Se un giorno si elimina e si reinstalla tutto, l'identità del worker cambia: vanno aggiornati i due punti che contengono `$WORKER`.

### 8.4 Se le notifiche non arrivano

Google documenta questo collegamento per le macchine virtuali di Azure, non per Container Apps: **va provato con risorse vere**. Nei log del worker, `Notifica …` riporta il passo che fallisce:

| Causa nel log | Che cosa controllare |
|---|---|
| `identita` | Il passo 8.2: l'applicazione, il suo indirizzo `api://` o `az ad sp create` |
| `sts_400` | L'emittente del token: può essere `https://sts.windows.net/TENANT/`, con o senza barra finale, o `https://login.microsoftonline.com/TENANT/v2.0`. Si corregge con `gcloud iam workload-identity-pools providers update-oidc entra --issuer-uri …`. Oppure `FIREBASE_RISORSA` diverso da `--allowed-audiences` |
| `iam_403` | L'ultimo permesso del passo 8.3, che può impiegare qualche minuto |
| `fcm_403` | Il ruolo `firebasecloudmessaging.admin`, o l'API `fcm.googleapis.com` spenta |

Se non funziona, l'alternativa è una chiave dell'account di servizio conservata in Key Vault. È meno sicura, perché non scade, e il codice oggi non la prevede: va deciso prima.

## 9. Aggiornare, ed eliminare tutto

- **Aggiornare:** `git pull`, poi `./deploy.sh`. I dati restano, e una versione più vecchia di quella installata viene rifiutata.
- **File eliminati:** le esportazioni si cancellano dopo 2 giorni, ma ogni file cancellato, ZIP compresi, resta recuperabile dal portale per altri 30 giorni, e fino ad allora se ne paga lo spazio (meno di 2 centesimi al mese per GB).
- **Eliminare:** `infra/elimina.sh`. Cancella anche i documenti della famiglia, senza i 30 giorni, e chiede di scrivere `elimina foresta`. Le immagini su GitHub e il progetto Firebase si tolgono a mano.
