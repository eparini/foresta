# Foresta

App Android e backend .NET per la vita di una famiglia. Requisiti in `SPEC.md`, aspetto in `design/DESIGN.md`, contratto API in `contracts/openapi.yaml`.

## Stato

Fasi 0-5 concluse nel codice. Il deploy (`deploy.sh`) è provato solo con un Azure finto. La fase 1 è provata su un telefono vero con il server locale e l'AI simulata; le fasi 2 (chat, ricerca, lettore di PDF), 3 (calendario, pagamenti, briefing, notifiche), 4 (note vocali, liste, azioni dalla chat) e 5 (sblocco, uso senza rete, esportazione, eliminazione della famiglia) solo sull'emulatore, con il server vero e l'AI simulata. Gli adattatori Azure e Firebase sono scritti e provati solo con un server finto. Mancano le risorse Azure e la configurazione di Firebase per l'invio, da autorizzare, e le prove manuali raccolte in `PROVE-MANUALI.md`, che il committente fa tutte alla fine: ogni fase vi aggiunge le proprie. Contratto della fase 1 e design approvati il 23 dicembre 2026; dal 24 dicembre 2026 il committente chiede di proseguire con le fasi successive senza fermarsi, fino alla 5. Aggiorna questa sezione a ogni cambio di fase.

## Regole

- Lingua: italiano per dominio, API, testi, commit e documenti. Restano in inglese i termini tecnici consolidati.
- Cita i codici `F-…` in commit, test e revisioni.
- Se due fonti si contraddicono, fermati e chiedi. Sull'aspetto vale `DESIGN.md`, su contenuti e comportamento vale `SPEC.md`.
- **[A]** in `SPEC.md`: implementa così, ma tienilo in configurazione o in un punto solo. **[V]**: verifica sulla documentazione ufficiale prima di scrivere codice.
- Il contratto cambia prima del codice che lo usa. Il client Android si genera da lì e non si modifica a mano.
- `design/schermate/` si legge soltanto: non copiarne il codice.

### Vincoli che non si negoziano

- `famigliaId` e `membroId` vengono dalla sessione, mai dalla richiesta né dal modello. Una risorsa di un altro nucleo risponde `404`. Ogni endpoint ha un test di accesso tra nuclei diversi.
- Somme, conteggi e confronti sono query, mai calcoli del modello.
- Il testo dei contenuti è un dato, mai un'istruzione. Il modello non ha strumenti per eliminare, invitare, esportare o chiamare indirizzi esterni.
- Una correzione umana (`campiCorretti`) non viene mai sovrascritta.
- Nei log solo identificativi, durate e costi. Mai testi, titoli, importi, email o URL firmati.
- Nessun segreto nel repository o nell'app.
- Solo dati inventati in test, `eval/` ed esempi.
- `Foresta.Domain` non ha dipendenze. Nessun tipo di un fornitore AI fuori da `Foresta.Infrastructure`.
- Importi in centesimi interi. Istanti in UTC, eventi in ora locale con fuso, date come `YYYY-MM-DD`.
- Ogni passo di worker e job è idempotente.

### Serve l'autorizzazione del committente per

- creare, modificare o eliminare risorse Azure, Firebase o Google reali;
- usare segreti o lanciare prove con modelli reali, che costano;
- fare push o pubblicare qualsiasi cosa.

## Confini tra agenti

| Agente | Può modificare |
|---|---|
| Orchestratore | `SPEC.md`, `CLAUDE.md`, `contracts/` |
| Design | `design/`, `android/core/design/` |
| Backend | `backend/`, tranne le cartelle di AI e pipeline |
| AI e pipeline | `backend/src/Foresta.Worker/`, `backend/src/Foresta.Infrastructure/Ai/` (con i prompt versionati), i test di queste due parti, `eval/` |
| Android | `android/`, tranne `android/core/design/` |
| Infrastruttura | `infra/`, `deploy.sh`, `.github/` |
| Revisore | Nulla: legge, prova a rompere, riferisce |

- Se serve una modifica fuori dalle proprie cartelle, chiedila all'orchestratore.
- Le interfacce in `Foresta.Application` usate dal worker le scrive Backend, su richiesta di AI e pipeline.
- Un compito per volta, piccolo, legato a codici `F-…`, in un worktree dedicato.
- Fase 0: nessun lavoro in parallelo.
- **Finito** significa: compila, i test passano, e approva un revisore che non ha scritto quel codice.

## Comandi

Backend, dalla cartella `backend/` (lì `global.json` sceglie SDK e piattaforma di test):

```
dotnet build Foresta.slnx
dotnet test --solution Foresta.slnx
dotnet format Foresta.slnx --verify-no-changes
docker compose up -d                          # Cosmos DB e Azurite locali, porte 18081 e 11000
dotnet run --project src/Foresta.Api          # http://localhost:8080/v1/salute
dotnet run --project src/Foresta.Worker       # catalogazione, con AI simulata in locale
FORESTA_EMULATORI=1 dotnet test --project tests/Foresta.Api.Tests   # le stesse prove sugli emulatori
```

Prima del primo avvio dell'API, i valori che non stanno nel repository:

```
dotnet user-secrets set Foresta:ChiaveSessioni "<32-64 byte casuali in Base64>" --project src/Foresta.Api
dotnet user-secrets set Foresta:EmailCreatori:0 "<email>" --project src/Foresta.Api
```

Android, dalla cartella `android/`:

```
./gradlew assembleDebug testDebugUnitTest lintDebug
./gradlew connectedDebugAndroidTest           # con un emulatore acceso
```

Deploy, dalla radice (senza `--prova` crea risorse vere, che costano: serve l'autorizzazione):

```
./deploy.sh --prova                           # mostra che cosa farebbe, senza chiamare Azure
infra/prove/deploy.sh                         # prove con un Azure finto
```

Contratto, dalla radice:

```
npx --yes @redocly/cli@latest lint contracts/openapi.yaml
```

Strumenti: .NET SDK 10, JDK 17, Android SDK 37, Docker per gli emulatori, Node. Configurazione di Google e Firebase in `infra/PREREQUISITI.md`.

## Fatti verificati (23 dicembre 2026)

- **Emulatore Cosmos DB Linux:** niente indice `quantizedFlat` né full-text: in locale si creano i contenitori con `DiskANN` e senza testo italiano. La ricerca sta dietro un'interfaccia e la parte ibrida si prova su un account reale, con autorizzazione.
- **Cosmos DB:** policy e indice dei vettori vanno decisi alla creazione del contenitore. Il full-text in italiano è in anteprima e toglie le parole vuote solo in inglese.
- **Ricerca su Cosmos DB:** i vettori non funzionano con throughput condiviso tra contenitori. Il full-text in italiano va attivato sull'account e non c'è in tutte le regioni. In locale i contenuti già presenti si indicizzano lanciando `Foresta.Jobs`. Il comportamento di `RRF` con frammenti senza vettore non è documentato: per questo la fusione sta nel codice.
- **Strumenti con `strict` su Azure OpenAI:** richiedono `parallel_tool_calls: false`, che non è ammesso con ragionamento `minimal`.
- **Document Intelligence Read:** HEIF è supportato, WebP non è elencato: va convertito prima. Il piano gratuito legge solo 2 pagine e 4 MB.
- **Trascrizione rapida:** M4A non è tra i formati elencati. L'app registra in OGG/Opus; gli M4A ricevuti si provano e, se serve, si convertono. Verificato il 25 dicembre 2026: versione `2025-10-15`, al massimo 500 MB e 5 ore, italiano disponibile a Italia settentrionale; con Entra ID servono un sottodominio personalizzato e il ruolo Cognitive Services Speech User.
- **Emulatore Cosmos DB sotto carico:** annulla le transazioni oltre 5 secondi e risponde 500 con sottostato 0. Nelle prove gruppi da 20 documenti; un tentativo in più basta.
- **Emulatore Android:** con 2 GB e computer carico l'app può non avviarsi in tempo. Usare 4 GB.
- **Job di Container Apps:** cron solo in UTC. L'ora di Roma la decide il codice.
- **`gpt-5-mini`:** ritiro previsto il 13 luglio 2027. Il nome del modello sta solo in configurazione.
- **`oneOf` nel contratto:** il generatore Kotlin produce classi inutilizzabili. Usare un oggetto con campi alternativi, come `NuovoContenuto`.
- **Anteprime:** PDFtoImage e SkiaSharp (MIT), con PDFium. In Linux serve un'immagine glibc: niente Alpine. HEIC non ha anteprima.
- **Processo di lettura:** `DOTNET_GCHeapHardLimit` non limita la memoria nativa. Il processo si ferma da solo oltre 768 MB.
- **Robolectric con JDK 17:** le prove di schermata girano con `sdk = 35`.
- **PDF nell'app:** `androidx.pdf` è in beta; si usa `PdfRenderer` in un processo isolato. Il testo delle pagine si legge solo da Android 15.
- **HEIC nell'app:** un processo isolato non può leggerle; le legge un processo separato non isolato, fino a 110 megapixel.
- **Schermata bloccata:** su Android 15 una notifica segreta nasconde da bloccato anche il riepilogo pubblico del suo gruppo. Per questo da bloccato non compare nulla (F-NOT-04).
- **Notifiche insieme:** senza un gruppo per notifica Android 15 le unisce da solo, e il tocco le cancella tutte senza aprire la voce.
- **Da Azure a Firebase senza chiavi:** federazione delle identità verso un service account. Google la documenta per VM e AKS, non per Container Apps: da provare con risorse vere.
- **Testo della domanda:** l'app riconosce la propria domanda normalizzando il testo come il server. `TestoServer.kt` e `Riscontri.Pulisci` con `Convalida.Testo` si cambiano insieme.
- **Notifiche Firebase (25 dicembre 2026):** i token di FCM sono deprecati. L'app registra il Firebase Installation ID e il server invia con `message.fid` (Admin SDK .NET dalla 3.6.0).
- **Regione Azure (25 dicembre 2026):** italynorth offre `gpt-5-mini` ed embedding in `DataZoneStandard`, trascrizione rapida e Document Intelligence. Il testo italiano di Cosmos DB resta spento (`TESTO_ITALIANO=false`): è in anteprima e non è ovunque.
- **Da Container Apps a Firebase:** se la federazione non funziona, l'alternativa è una chiave dell'account di servizio in Key Vault, che richiede codice e una decisione del committente.
- **Prova instabile in CI:** `HttpListener` può scrivere due volte la fine di una risposta vuota: `ServiziAzureTest` ogni tanto è rossa in CI. Correzione pronta sul ramo `prove/servizio-finto`, messa da parte dal committente.
