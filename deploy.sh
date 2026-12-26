#!/usr/bin/env bash
# Porta Foresta su Azure con un solo comando (SPEC 15), da Git Bash o Linux:
#   ./deploy.sh              controlla, mostra che cosa creerà, chiede conferma, installa o aggiorna
#   ./deploy.sh --prova      mostra i passi senza chiamare Azure né pubblicare niente
#   ./deploy.sh --senza-apk  salta l'app Android
# Si può rilanciare sempre: non perde dati, e se si era fermato a metà riprende.
set -Eeuo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
# shellcheck source=infra/comuni.sh
source infra/comuni.sh

readonly MODELLO_CHAT=gpt-5-mini VERSIONE_CHAT=2025-08-07 CAPACITA_CHAT=100
readonly MODELLO_VETTORI=text-embedding-3-large VERSIONE_VETTORI=1 CAPACITA_VETTORI=100
readonly PAUSA=${FORESTA_PAUSA:-15} # Secondi tra un tentativo e l'altro.
readonly PROGRAMMI=(api worker job)
job_da_guardare=no
da_ricordare=() # Ciò che non ha fermato il deploy ma va sistemato: torna nel riepilogo.

apk=si
for argomento in "$@"; do
  case $argomento in
    --prova) prova=si ;;
    --senza-apk) apk=no ;;
    -h | --aiuto) sed -n '2,6s/^# \{0,1\}//p' "$0"; exit 0 ;;
    *) fermo "opzione sconosciuta: $argomento" ;;
  esac
done

lavoro=$(mktemp -d)
chmod 700 "$lavoro"
trap 'rm -rf "$lavoro"' EXIT
trap 'printf "\n## Fermo durante: %s. Risolto il problema, rilancia ./deploy.sh: riprende da qui senza perdere dati.\n" "$passo" >&2' ERR

# ---------------------------------------------------------------- 1. controlli
titolo "1. Controlli"
REGIONE=italynorth GRUPPO=foresta BUDGET_MENSILE=10 TESTO_ITALIANO=false API_SEMPRE_ACCESA=0
FIREBASE_PROGETTO='' FIREBASE_RISORSA='' FIREBASE_PROVIDER='' FIREBASE_ACCOUNT='' FIRMA_FILE='' FIRMA_ALIAS=foresta
file_configurazione=${FORESTA_CONFIGURAZIONE:-infra/.env}
if [ "$prova" = si ] && [ ! -f "$file_configurazione" ]; then
  avviso "manca $file_configurazione: uso valori di esempio"
  SOTTOSCRIZIONE=00000000-0000-0000-0000-000000000000 EMAIL_CREATORI=esempio@example.com EMAIL_AVVISI=esempio@example.com
else
  configurazione "$file_configurazione"
fi
REGIONE_SPEECH=${REGIONE_SPEECH:-$REGIONE} REGIONE_OCR=${REGIONE_OCR:-$REGIONE}

for strumento in az docker git curl; do
  command -v "$strumento" >/dev/null || fermo "manca $strumento (infra/PREREQUISITI.md)"
done
[[ $GRUPPO =~ ^[A-Za-z0-9_-]{1,80}$ ]] || fermo "GRUPPO: solo lettere, cifre, trattini"
[[ $BUDGET_MENSILE =~ ^[1-9][0-9]{0,4}$ ]] || fermo "BUDGET_MENSILE: un numero intero"
[[ $API_SEMPRE_ACCESA =~ ^[01]$ ]] || fermo "API_SEMPRE_ACCESA: 0 o 1"
[[ $TESTO_ITALIANO =~ ^(true|false)$ ]] || fermo "TESTO_ITALIANO: true o false"

elenco_email() {
  local nome=$1 una
  local -a tutte
  IFS=',' read -ra tutte <<< "${2,,}"
  for una in ${tutte[@]+"${tutte[@]}"}; do
    una=${una//[[:space:]]/}
    [ -z "$una" ] && continue
    [[ $una =~ ^[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}$ ]] || fermo "$nome: un indirizzo non è valido"
    printf '%s\n' "$una"
  done
}
creatori_testo=$(elenco_email EMAIL_CREATORI "${EMAIL_CREATORI:-}")
avvisi_testo=$(elenco_email EMAIL_AVVISI "${EMAIL_AVVISI:-}")
[ -n "$creatori_testo" ] || fermo "EMAIL_CREATORI è vuoto: nessuno potrebbe creare la famiglia"
[ -n "$avvisi_testo" ] || fermo "EMAIL_AVVISI è vuoto: nessuno riceverebbe gli avvisi di spesa"
mapfile -t creatori <<< "$creatori_testo"
mapfile -t avvisi <<< "$avvisi_testo"

firebase=null
case "${FIREBASE_PROGETTO:+1}${FIREBASE_RISORSA:+1}${FIREBASE_PROVIDER:+1}${FIREBASE_ACCOUNT:+1}" in
  1111)
    # Le stesse forme che il worker pretende all'avvio.
    [[ $FIREBASE_PROGETTO =~ ^[a-z][a-z0-9-]{4,28}[a-z0-9]$ ]] || fermo "FIREBASE_PROGETTO non valido"
    [[ $FIREBASE_RISORSA =~ ^api://[A-Za-z0-9./_-]+$ ]] || fermo "FIREBASE_RISORSA: api://…"
    [[ $FIREBASE_PROVIDER =~ ^//iam\.googleapis\.com/projects/[0-9]+/locations/global/workloadIdentityPools/[a-z0-9-]+/providers/[a-z0-9-]+$ ]] || fermo "FIREBASE_PROVIDER: //iam.googleapis.com/projects/NUMERO/…"
    [[ $FIREBASE_ACCOUNT =~ ^[a-z0-9-]+@[a-z0-9-]+\.iam\.gserviceaccount\.com$ ]] || fermo "FIREBASE_ACCOUNT: …@….iam.gserviceaccount.com"
    firebase="{\"progetto\":\"$FIREBASE_PROGETTO\",\"risorsa\":\"$FIREBASE_RISORSA\",\"provider\":\"$FIREBASE_PROVIDER\",\"account\":\"$FIREBASE_ACCOUNT\"}"
    ;;
  '') avviso "Firebase non configurato: tutto funziona, ma il telefono non riceve notifiche" ;;
  *) fermo "le voci FIREBASE_… vanno compilate tutte e quattro, o lasciate tutte vuote" ;;
esac

commit=$(git rev-parse HEAD)
versione="0.5.$(git rev-list --count HEAD)" # Cresce a ogni commit: /salute la riporta.
[ "$(git rev-parse --is-shallow-repository)" = false ] || fermo "la copia del repository è parziale: 'git fetch --unshallow'"
if [ -n "$(git status --porcelain)" ]; then
  [ "$prova" = si ] || fermo "ci sono modifiche non salvate in Git: l'immagine non corrisponderebbe a nessuna versione"
  avviso "modifiche non salvate in Git: senza --prova mi fermerei"
fi
proprietario=$(git remote get-url origin | sed -nE 's#^(https://([^/@]+@)?github\.com/|git@github\.com:)([^/]+)/.*#\3#p' | tr '[:upper:]' '[:lower:]')
[ -n "$proprietario" ] || fermo "il repository 'origin' non è su GitHub"
registro="ghcr.io/$proprietario"

if [ "$apk" = si ]; then
  for strumento in java keytool; do
    command -v "$strumento" >/dev/null || fermo "manca il JDK 17: installalo, o usa --senza-apk"
  done
  sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
  if [ -z "$sdk" ] && [ -n "${LOCALAPPDATA:-}" ]; then sdk="$(cygpath -u "$LOCALAPPDATA")/Android/Sdk"; fi
  [ -d "${sdk:-$HOME/Android/Sdk}/build-tools" ] || fermo "non trovo l'SDK Android: imposta ANDROID_HOME, o usa --senza-apk"
  sdk=${sdk:-$HOME/Android/Sdk}
  strumenti_apk=$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)
  [ -f "$strumenti_apk/lib/apksigner.jar" ] || fermo "nell'SDK Android manca apksigner"
  if [ ! -f android/app/google-services.json ]; then
    [ "$firebase" = null ] || [ "$prova" = si ] || fermo "manca android/app/google-services.json: l'app non riceverebbe notifiche"
    avviso "manca android/app/google-services.json: l'app non riceverà notifiche"
  fi
  if [ "$prova" = no ]; then
    [ -f "$FIRMA_FILE" ] || fermo "FIRMA_FILE non esiste: crea la chiave di firma (infra/PREREQUISITI.md), o usa --senza-apk"
    # Solo keytool e apksigner la ricevono, nel loro ambiente: né gli altri programmi né la riga di comando la vedono.
    parola=${FORESTA_FIRMA_PASSWORD:-}
    unset FORESTA_FIRMA_PASSWORD
    if [ -z "$parola" ]; then
      read -rsp "   Password della chiave di firma dell'app: " parola
      printf '\n'
    fi
    FORESTA_FIRMA_PASSWORD=$parola keytool -list -keystore "$(percorso "$FIRMA_FILE")" -alias "$FIRMA_ALIAS" -storepass:env FORESTA_FIRMA_PASSWORD >/dev/null 2>&1 \
      || fermo "password o alias della chiave di firma sbagliati"
  fi
fi

if [ "$prova" = no ]; then docker info >/dev/null 2>&1 || fermo "Docker non è acceso"; fi
accesso_azure
io=$(leggi 00000000-0000-0000-0000-000000000000 ad signed-in-user show --query id) || fermo "serve l'accesso con un utente, non con un'applicazione"
ruoli=$(leggi Owner role assignment list --assignee "$io" --include-groups --include-inherited --scope "/subscriptions/$SOTTOSCRIZIONE" --query "[].roleDefinitionName")
if ! grep -qx Owner <<< "$ruoli" \
  && ! { grep -qx Contributor <<< "$ruoli" && grep -Eqx 'User Access Administrator|Role Based Access Control Administrator' <<< "$ruoli"; }; then
  fermo "sulla sottoscrizione serve il ruolo Owner (o Contributor con User Access Administrator): il deploy assegna permessi"
fi

modello() {
  local offerta
  offerta=$(leggi DataZoneStandard cognitiveservices model list --location "$REGIONE" \
    --query "[?model.name=='$1' && model.version=='$2'].model.skus[].name") || fermo "non riesco a leggere i modelli disponibili in $REGIONE"
  grep -qx DataZoneStandard <<< "$offerta" || fermo "$1 $2 non è offerto in $REGIONE con elaborazione nella zona dati UE"
}
modello "$MODELLO_CHAT" "$VERSIONE_CHAT"
modello "$MODELLO_VETTORI" "$VERSIONE_VETTORI"
servizio() {
  local offerta
  offerta=$(leggi S0 cognitiveservices account list-skus --kind "$1" --location "$2" --query "[].name") || fermo "non riesco a leggere i servizi disponibili in $2"
  grep -qx S0 <<< "$offerta" || fermo "$1 non è offerto in $2: indica un'altra regione UE in $3"
}
servizio FormRecognizer "$REGIONE_OCR" REGIONE_OCR
servizio SpeechServices "$REGIONE_SPEECH" REGIONE_SPEECH
case $REGIONE_SPEECH in # Dove c'è la trascrizione rapida, nell'UE (documentazione del 25 dicembre 2026).
  italynorth | francecentral | germanywestcentral | northeurope | swedencentral | westeurope) ;;
  *) fermo "in $REGIONE_SPEECH non c'è la trascrizione rapida: indica REGIONE_SPEECH" ;;
esac

gruppo=$(stato_gruppo) || fermo "non riesco a leggere il gruppo $GRUPPO"
[ "$gruppo" != altro ] || fermo "il gruppo $GRUPPO esiste ma non è di Foresta: scegli un altro nome in GRUPPO"
installati=''
if [ "$gruppo" = si ]; then
  posto=$(leggi "$REGIONE" group show --name "$GRUPPO" --query location)
  [ "$posto" = "$REGIONE" ] || fermo "Foresta è già in $posto: rimetti REGIONE=$posto, i dati non si spostano da soli"
  # Mai indietro: ogni versione installata deve essere nella storia di quella da installare.
  installati=$(leggi '' resource list --resource-group "$GRUPPO" --query "[?tags.commit].tags.commit" | sort -u)
  for installato in $installati; do
    git cat-file -e "$installato^{commit}" 2>/dev/null || fermo "su Azure c'è una versione che questa copia non conosce (${installato:0:12}): aggiorna con 'git pull'"
    git merge-base --is-ancestor "$installato" "$commit" || fermo "su Azure c'è una versione più nuova o diversa (${installato:0:12}): non torno indietro"
  done
else
  quota() {
    local usati
    usati=$(leggi $'0\t1000' cognitiveservices usage list --location "$REGIONE" --query "[?name.value=='OpenAI.DataZoneStandard.$1'].[currentValue,limit]") \
      || { avviso "non riesco a leggere la quota di $1: se non basta, il passo 3 si ferma"; return 0; }
    [ -n "$usati" ] || { avviso "Azure non riporta la quota di $1 in $REGIONE: se manca, il passo 3 si ferma. Una prova gratuita può non averne"; return 0; }
    awk -v servono="$2" 'NF == 2 && $2 - $1 < servono { male = 1 } END { exit male }' <<< "$usati" \
      || fermo "la sottoscrizione non ha abbastanza quota per $1 in $REGIONE: chiedila nel portale, o riduci CAPACITA in deploy.sh"
  }
  quota "$MODELLO_CHAT" "$CAPACITA_CHAT"
  quota "$MODELLO_VETTORI" "$CAPACITA_VETTORI"
fi
dico "tutto a posto: versione $versione, commit ${commit:0:12}, regione $REGIONE"

# ---------------------------------------------------------------- 2. elenco e conferma
titolo "2. Che cosa sto per fare"
cat <<ELENCO
   Sottoscrizione $SOTTOSCRIZIONE, gruppo di risorse "$GRUPPO" $([ "$gruppo" = si ] && echo "(già presente: aggiorno, i dati restano)" || echo "(nuovo)")

   Risorsa                                     Quanto costa
   Cosmos DB serverless, 13 contenitori        letture, scritture e GB usati
   Storage: file, esportazioni, due code       GB e operazioni
   Azure OpenAI: $MODELLO_CHAT,                  token usati
     $MODELLO_VETTORI
   Document Intelligence                       pagine lette
   Speech                                      ore trascritte
   Container Apps: API, worker, job orario     $([ "$API_SEMPRE_ACCESA" = 1 ] && echo "API SEMPRE ACCESA: si paga di continuo" || echo "spenti a riposo; quota gratuita mensile")
   Key Vault                                   letture dei segreti
   Log Analytics, al massimo 0,1 GB al giorno  gratis fino a 5 GB al mese
   3 identità gestite e i loro permessi        gratis
   Budget con avviso per email                 gratis; avvisa a $BUDGET_MENSILE al mese, NON ferma la spesa

   Pubblico su $registro, visibili a chiunque: foresta-api, foresta-worker, foresta-job
   Notifiche: $([ "$firebase" = null ] && echo spente || echo "attive, progetto $FIREBASE_PROGETTO")
   App Android: $([ "$apk" = si ] && echo "APK firmato, solo su questo computer" || echo no)
ELENCO
if [ "$prova" = si ]; then
  dico "[prova] qui chiederei conferma"
else
  risposta=
  read -rp $'\n   Da qui in poi si crea e si può spendere. Scrivi SI per continuare: ' risposta || true
  [ "$risposta" = SI ] || { printf '\n   Annullato: non ho creato né modificato niente.\n'; exit 0; }
fi

# ---------------------------------------------------------------- 3. risorse
# I parametri passano da un file: niente problemi di virgolette tra Windows e Linux.
parametri() {
  local file="$lavoro/$1.json" coppia separatore=''
  shift
  {
    # shellcheck disable=SC2016
    printf '{"$schema":"https://schema.management.azure.com/schemas/2019-04-01/deploymentParameters.json#","contentVersion":"1.0.0.0","parameters":{'
    for coppia in "$@"; do
      printf '%s"%s":{"value":%s}' "$separatore" "${coppia%%=*}" "${coppia#*=}"
      separatore=,
    done
    printf '}}'
  } > "$file"
  printf '@%s' "$(percorso "$file")"
}
json_elenco() { local IFS=,; printf '[%s]' "$(printf '"%s",' "$@" | sed 's/,$//')"; }

titolo "3. Risorse, permessi e budget"
for spazio in Microsoft.App Microsoft.CognitiveServices Microsoft.Consumption Microsoft.DocumentDB Microsoft.Insights Microsoft.KeyVault Microsoft.ManagedIdentity Microsoft.OperationalInsights Microsoft.Storage; do
  [ "$(leggi NotRegistered provider show --namespace "$spazio" --query registrationState)" = Registered ] || scrivi provider register --namespace "$spazio" --wait
done
[ "$gruppo" = si ] || scrivi group create --name "$GRUPPO" --location "$REGIONE" --tags app=foresta
dico "la prima volta servono alcuni minuti"
scrivi deployment group create --resource-group "$GRUPPO" --name foresta-base --mode Incremental --template-file infra/base.bicep \
  --parameters "$(parametri base "regione=\"$REGIONE\"" "regioneSpeech=\"$REGIONE_SPEECH\"" "regioneOcr=\"$REGIONE_OCR\"" "chiInstalla=\"$io\"" "testoItaliano=$TESTO_ITALIANO" \
    "modelloChat=\"$MODELLO_CHAT\"" "versioneChat=\"$VERSIONE_CHAT\"" "capacitaChat=$CAPACITA_CHAT" \
    "modelloVettori=\"$MODELLO_VETTORI\"" "versioneVettori=\"$VERSIONE_VETTORI\"" "capacitaVettori=$CAPACITA_VETTORI")"
deposito=$(leggi foresta-prova deployment group show --resource-group "$GRUPPO" --name foresta-base --query properties.outputs.depositoSegreti.value)
[ -n "$deposito" ] || fermo "il deploy delle risorse non ha restituito il nome di Key Vault"

# La data di inizio di un budget deve stare nel mese in corso: se è già giusto non si tocca, se è cambiato si rifà.
indirizzo_budget="https://management.azure.com/subscriptions/$SOTTOSCRIZIONE/resourceGroups/$GRUPPO/providers/Microsoft.Consumption/budgets"
email_ordinate=$(printf '%s\n' "${avvisi[@]}" | LC_ALL=C sort | paste -sd, -) # Lo stesso ordine di Azure CLI.
# Su una sottoscrizione nuova la gestione dei costi può mancare fino a 48 ore, e risponde SubscriptionNotFound o NotFound:
# https://learn.microsoft.com/azure/cost-management-billing/costs/cost-management-error-codes (25 dicembre 2026).
# Solo questi errori si tollerano, e solo qui: la sottoscrizione esiste di certo, il passo prima ci ha appena creato le risorse.
senza_budget() {
  if ! grep -Eqw 'SubscriptionNotFound|NotFound' "$lavoro/errore"; then
    cat "$lavoro/errore" >&2
    fermo "il budget non si crea, e senza non continuo. Se la sottoscrizione ha meno di 48 ore, riprova domani"
  fi
  da_ricordare+=("BUDGET NON CREATO: nessuno ti avvisa se la spesa cresce. La sottoscrizione è nuova e può volerci fino a 48 ore: rilancia ./deploy.sh dopodomani. Se dopo 48 ore si ripete, questo tipo di sottoscrizione può non essere supportato: controlla la spesa nel portale")
  avviso "${da_ricordare[-1]}"
}
budget_possibile=si
attuale=$(leggi '' rest --method get --url "$indirizzo_budget?api-version=2024-08-01" \
  --query "value[?name=='foresta'].join('|', [to_string(properties.amount), join(',', sort(properties.notifications.raggiunto.contactEmails))])" 2> "$lavoro/errore") || { senza_budget; budget_possibile=no; }
[ "$prova" = no ] || cat "$lavoro/errore" >&2
if [ "$budget_possibile" = si ] && [ "$attuale" != "$BUDGET_MENSILE|$email_ordinate" ] && [ "$attuale" != "$BUDGET_MENSILE.0|$email_ordinate" ]; then
  [ -z "$attuale" ] || scrivi rest --method delete --url "$indirizzo_budget/foresta?api-version=2024-08-01"
  if ! scrivi deployment group create --resource-group "$GRUPPO" --name foresta-budget --mode Incremental --template-file infra/budget.bicep \
    --parameters "$(parametri budget "importo=$BUDGET_MENSILE" "email=$(json_elenco "${avvisi[@]}")" "inizio=\"$(date -u +%Y-%m-01)\"")" 2> "$lavoro/errore"; then
    senza_budget
  fi
fi

# ---------------------------------------------------------------- 4. segreti
titolo "4. Segreti in Key Vault"
# I permessi appena dati possono impiegare qualche minuto. Finché l'elenco non si legge non si scrive niente: scambiare
# un errore per "non c'è" sostituirebbe la chiave delle sessioni e farebbe uscire tutti.
nomi=
for tentativo in $(seq 20); do
  if nomi=$(leggi '' keyvault secret list --vault-name "$deposito" --query "[].name" 2>"$lavoro/errore"); then break; fi
  [ "$tentativo" -lt 20 ] || { cat "$lavoro/errore" >&2; fermo "Key Vault non risponde"; }
  [ "$tentativo" -gt 1 ] || dico "aspetto che i permessi appena dati siano attivi"
  sleep "$PAUSA"
done
# Il valore passa da un file, non dalla riga di comando, e non si stampa mai.
segreto() {
  printf '%s' "$2" > "$lavoro/segreto"
  scrivi keyvault secret set --vault-name "$deposito" --name "$1" --file "$(percorso "$lavoro/segreto")" --encoding utf-8
  rm -f "$lavoro/segreto"
}
if grep -qx chiave-sessioni <<< "$nomi"; then
  dico "chiave delle sessioni: c'è già, resta quella"
else
  segreto chiave-sessioni "$(head -c 48 /dev/urandom | base64 | tr -d '\n')"
  dico "chiave delle sessioni: creata"
fi
for i in "${!creatori[@]}"; do
  if grep -qx "email-creatore-$i" <<< "$nomi" && [ "$(leggi '' keyvault secret show --vault-name "$deposito" --name "email-creatore-$i" --query value)" = "${creatori[i]}" ]; then continue; fi
  segreto "email-creatore-$i" "${creatori[i]}"
done
dico "email che possono creare la famiglia: ${#creatori[@]}"

# ---------------------------------------------------------------- 5. immagini
titolo "5. Immagini"
# Come le vedrà Container Apps: senza credenziali. Stampa l'impronta, o niente se l'immagine manca o è privata.
impronta_pubblica() {
  local nome=$1 etichetta=$2 gettone
  gettone=$(curl -s -m 30 "https://ghcr.io/token?scope=repository:$proprietario/$nome:pull" | sed -nE 's/.*"token" *: *"([^"]+)".*/\1/p') || return 0
  [ -n "$gettone" ] || return 0
  curl -s -m 30 -I -H "Authorization: Bearer $gettone" \
    -H 'Accept: application/vnd.oci.image.index.v1+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json, application/vnd.docker.distribution.manifest.list.v2+json' \
    "https://ghcr.io/v2/$proprietario/$nome/manifests/$etichetta" \
    | tr -d '\r' | awk 'NR == 1 && $2 != 200 { exit } tolower($1) == "docker-content-digest:" { print $2 }' || true
}
etichetta="$versione-${commit:0:12}"
declare -A immagini
private=()
for programma in "${PROGRAMMI[@]}"; do
  nome="foresta-$programma"
  if [ "$prova" = si ]; then
    dico "[prova] compilerei, controllerei e pubblicherei $registro/$nome:$etichetta"
    immagini[$programma]="$registro/$nome@sha256:$(printf '0%.0s' {1..64})"
    continue
  fi
  impronta=$(impronta_pubblica "$nome" "$etichetta")
  # Un'etichetta non si ripubblica mai: se c'è, è già quella di questo commit.
  if [ -z "$impronta" ] && ! docker buildx imagetools inspect "$registro/$nome:$etichetta" >/dev/null 2>&1; then
    dico "$nome: compilo"
    docker build --quiet --platform linux/amd64 --provenance=false --file infra/immagini/Dockerfile --target "$programma" --build-arg "VERSIONE=$versione" \
      --label "org.opencontainers.image.source=https://github.com/$proprietario/foresta" --label "org.opencontainers.image.revision=$commit" \
      --tag "$registro/$nome:$etichetta" backend >/dev/null
    printf '%s\n' "$SOTTOSCRIZIONE" "$deposito" "${creatori[@]}" "${avvisi[@]}" | bash infra/controlla-immagine.sh "$registro/$nome:$etichetta" \
      || fermo "l'immagine $nome contiene qualcosa che non deve: non la pubblico"
    dico "$nome: nessun segreto, pubblico"
    docker push --quiet "$registro/$nome:$etichetta" >/dev/null || fermo "pubblicazione rifiutata: entra con 'docker login ghcr.io' (infra/PREREQUISITI.md)"
    impronta=$(impronta_pubblica "$nome" "$etichetta")
  fi
  if [ -z "$impronta" ]; then
    private+=("$nome")
  else
    immagini[$programma]="$registro/$nome@$impronta"
    dico "$nome: pubblicata"
  fi
done
if [ ${#private[@]} -gt 0 ]; then
  avviso "GitHub crea i pacchetti privati, e Azure non può scaricarli. Rendili pubblici una volta sola:"
  for nome in "${private[@]}"; do avviso "  https://github.com/users/$proprietario/packages/container/$nome/settings → Change visibility → Public"; done
  fermo "poi rilancia ./deploy.sh: riprende da qui, senza ricompilare"
fi

# ---------------------------------------------------------------- 6. database e programmi
titolo "6. Programmi"
dico "contenitori e indici del database sono già stati creati al passo 3, da infra/cosmos.json"
for tentativo in 1 2 3; do
  if scrivi deployment group create --resource-group "$GRUPPO" --name foresta-app --mode Incremental --template-file infra/app.bicep \
    --parameters "$(parametri app "regione=\"$REGIONE\"" "commit=\"$commit\"" "immagineApi=\"${immagini[api]}\"" "immagineWorker=\"${immagini[worker]}\"" "immagineJob=\"${immagini[job]}\"" \
      "numeroCreatori=${#creatori[@]}" "testoItaliano=$TESTO_ITALIANO" "modelloChat=\"$MODELLO_CHAT\"" "modelloVettori=\"$MODELLO_VETTORI\"" \
      "apiSempreAccesa=$API_SEMPRE_ACCESA" "firebase=$firebase")"; then break; fi
  [ "$tentativo" -lt 3 ] || fermo "i programmi non partono: leggi l'errore qui sopra"
  dico "riprovo: i permessi appena dati possono non essere ancora attivi"
  sleep $((PAUSA * 4))
done
indirizzo=$(leggi https://foresta-api.esempio.italynorth.azurecontainerapps.io deployment group show --resource-group "$GRUPPO" --name foresta-app --query properties.outputs.indirizzo.value)
[[ $indirizzo == https://* ]] || fermo "non trovo l'indirizzo dell'API"

# ---------------------------------------------------------------- 7. prova minima
titolo "7. Prova minima"
if [ "$prova" = si ]; then
  dico "[prova] aspetterei $indirizzo/v1/salute con la versione $versione, poi lancerei una volta il job e guarderei il worker"
else
  salute=
  for _ in $(seq 40); do
    salute=$(curl -s -m 20 "$indirizzo/v1/salute" || true)
    [[ $salute == *"\"versione\":\"$versione\""* ]] && break
    sleep "$PAUSA"
  done
  [[ $salute == *"\"versione\":\"$versione\""* ]] || fermo "l'API non risponde con la versione $versione. Log: az containerapp logs show -g $GRUPPO -n foresta-api"
  codice=$(curl -s -m 20 -o /dev/null -w '%{http_code}' "$indirizzo/v1/famiglia" || true)
  [ "$codice" = 401 ] || fermo "senza accesso l'API deve rispondere 401, non $codice"
  dico "API: attiva, e chiusa a chi non è entrato"

  # Il job usa davvero database, file e coda con la sua identità.
  # Si aspetta quanto può durare, riprese comprese (replicaTimeout), più 5 minuti per l'avvio.
  limite=$(sed -nE 's/^ *replicaTimeout: ([0-9]+).*/\1/p' infra/app.bicep)
  for tentativo in 1 2 3; do
    esecuzione=$(leggi '' containerapp job start --resource-group "$GRUPPO" --name foresta-job --query name)
    stato=
    for _ in $(seq $(((limite + 300) / 15))); do
      stato=$(leggi '' containerapp job execution show --resource-group "$GRUPPO" --name foresta-job --job-execution-name "$esecuzione" --query properties.status) || stato=
      case $stato in Succeeded | Failed | Stopped | Degraded) break ;; esac
      sleep "$PAUSA"
    done
    # Se non ha finito in tempo, rilanciarlo farebbe solo aspettare ancora.
    case $stato in Failed | Stopped | Degraded) ;; *) break ;; esac
    [ "$tentativo" -lt 3 ] || break
    dico "il job non è riuscito, riprovo: i permessi appena dati possono non essere ancora attivi"
    sleep $((PAUSA * 4))
  done
  if [ "$stato" = Succeeded ]; then
    dico "job: database, file e coda raggiungibili"
  else
    # Il job segnala un errore anche per una sola voce non riuscita, e la riprende da solo ogni ora: non basta per fermarsi.
    job_da_guardare=si
    da_ricordare+=("IL JOB ORARIO NON HA FINITO BENE (${stato:-nessuna risposta}): può essere una sola voce, o un permesso che manca. Guarda perché: az containerapp job logs show -g $GRUPPO -n foresta-job --container job")
    avviso "${da_ricordare[-1]}"
  fi

  stato=$(leggi '' containerapp revision list --resource-group "$GRUPPO" --name foresta-worker --query "[?properties.active].join(' ', [to_string(properties.healthState), to_string(properties.runningState)])")
  if grep -Eq 'Unhealthy|Failed|Degraded' <<< "$stato"; then fermo "il worker non parte. Log: az containerapp logs show -g $GRUPPO -n foresta-worker"; fi
  dico "worker: ${stato:-in avvio}; si accende da solo quando arriva un documento"
fi

# ---------------------------------------------------------------- 8. app
file_apk=
if [ "$apk" = si ]; then
  titolo "8. App Android"
  if [ "$prova" = si ]; then
    dico "[prova] compilerei l'app con foresta.indirizzoApi=$indirizzo/v1/ e la firmerei con FIRMA_FILE"
  else
    (cd android && ANDROID_HOME="$(percorso "$sdk")" "${FORESTA_GRADLEW:-./gradlew}" --quiet :app:assembleRelease "-Pforesta.indirizzoApi=$indirizzo/v1/")
    mkdir -p build
    file_apk="build/foresta-$versione.apk"
    FORESTA_FIRMA_PASSWORD=$parola java -jar "$(percorso "$strumenti_apk/lib/apksigner.jar")" sign --ks "$(percorso "$FIRMA_FILE")" --ks-key-alias "$FIRMA_ALIAS" --ks-pass env:FORESTA_FIRMA_PASSWORD \
      --out "$file_apk" android/app/build/outputs/apk/release/app-release-unsigned.apk
    java -jar "$(percorso "$strumenti_apk/lib/apksigner.jar")" verify --print-certs "$file_apk" > "$lavoro/firma"
    sha1=$(sed -nE 's/.*certificate SHA-1 digest: ([0-9a-f]{40}).*/\1/p' "$lavoro/firma" | head -n 1 | sed 's/../&:/g; s/:$//' | tr '[:lower:]' '[:upper:]')
    dico "firmata"
  fi
fi

# ---------------------------------------------------------------- riepilogo
titolo "Riepilogo$([ "$prova" = si ] && echo " della prova: non ho chiamato Azure né pubblicato niente")"
dico "API:        $indirizzo/v1/"
dico "Versione:   $versione, commit ${commit:0:12}"
for programma in "${PROGRAMMI[@]}"; do dico "Immagine:   ${immagini[$programma]}"; done
dico "Segreti:    in Key Vault $deposito"
[ -z "$file_apk" ] || dico "App:        $file_apk"
[ -z "${sha1:-}" ] || dico "SHA-1:      $sha1 (deve essere quello del client OAuth Android)"
[ "$firebase" != null ] || dico "Da fare:    notifiche (infra/PREREQUISITI.md, Firebase)"
dico "Spesa:      https://portal.azure.com → Gestione dei costi. L'avviso è a $BUDGET_MENSILE al mese e non ferma la spesa."
dico "Per eliminare tutto: infra/elimina.sh"
for cosa in ${da_ricordare[@]+"${da_ricordare[@]}"}; do avviso "$cosa"; done
# Installato, ma da guardare: chi lancia deploy.sh da un altro programma lo capisce dall'uscita.
[ "$job_da_guardare" = no ] || exit 2
