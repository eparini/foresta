#!/usr/bin/env bash
# Prova deploy.sh ed elimina.sh con az, docker, curl e gradle finti, in una copia temporanea del repository.
# Nessuna chiamata esce da questo computer.   infra/prove/deploy.sh
set -euo pipefail
radice=$(cd "$(dirname "$0")/../.." && pwd)
lavoro=$(mktemp -d)
trap 'rm -rf "$lavoro"' EXIT
export FINTO="$lavoro/finto" FORESTA_PAUSA=0 FORESTA_FIRMA_PASSWORD=parola-finta ANDROID_HOME="$lavoro/sdk"
export FORESTA_CONFIGURAZIONE="$lavoro/configurazione" FORESTA_GRADLEW="$radice/infra/prove/finti/gradlew"
export PATH="$radice/infra/prove/finti:$PATH"
export GIT_AUTHOR_NAME=prova GIT_AUTHOR_EMAIL=prova@example.com GIT_COMMITTER_NAME=prova GIT_COMMITTER_EMAIL=prova@example.com
sottoscrizione=22222222-2222-2222-2222-222222222222

git clone -q --no-hardlinks "$radice" "$lavoro/copia"
# Si provano gli script come sono ora, anche se non ancora in Git.
rm -rf "$lavoro/copia/infra" && cp -r "$radice/infra" "$lavoro/copia/infra" && cp "$radice/deploy.sh" "$lavoro/copia/"
rm -f "$lavoro/copia/infra/.env"
cd "$lavoro/copia"
git remote set-url origin https://github.com/Famiglia-Prova/foresta.git
git add -A && { git diff --cached --quiet || git commit -qm "Script in prova"; }
mkdir -p "$ANDROID_HOME/build-tools/36.0.0/lib" && touch "$ANDROID_HOME/build-tools/36.0.0/lib/apksigner.jar" "$lavoro/chiave.jks"

caso() { echo "-- $*"; }
errore() { echo "NO  $*" >&2; sed 's/^/    /' "$lavoro/uscita" >&2; exit 1; }
nuovo() {
  rm -rf "$FINTO" build android/app/build && mkdir -p "$FINTO/app"
  : > "$FINTO/chiamate"
  echo "$sottoscrizione" > "$FINTO/sottoscrizione"
  echo Owner > "$FINTO/ruoli"
  echo DataZoneStandard > "$FINTO/modelli"
  echo "0.5.$(git rev-list --count HEAD)" > "$FINTO/versione"
  echo innocuo > "$FINTO/app/Foresta.Api.dll"
  tar -cf "$FINTO/immagine.tar" -C "$FINTO" app
  cat > "$FORESTA_CONFIGURAZIONE" <<CONF
SOTTOSCRIZIONE=$sottoscrizione
EMAIL_CREATORI=Mamma@example.com, papa@example.com
EMAIL_AVVISI=avvisi@example.com
FIRMA_FILE=$lavoro/chiave.jks
CONF
}
# lancia <esito atteso> <risposta> <comando…>
lancia() {
  local atteso=$1 risposta=$2 esito=0
  shift 2
  printf '%s\n' "$risposta" | bash "$@" > "$lavoro/uscita" 2>&1 || esito=$?
  [ "$esito" = "$atteso" ] || errore "uscita $esito invece di $atteso: $*"
}
contiene() { grep -qF -- "$1" "$lavoro/uscita" || errore "manca nell'uscita: $1"; }
modifiche() { grep -Ec '^az .*( create| set| delete| register| purge| start)( |$)|^az rest --method delete|^docker (build |push)' "$FINTO/chiamate" || true; }
senza_modifiche() { [ "$(modifiche)" = 0 ] || errore "ha modificato qualcosa: $(cat "$FINTO/chiamate")"; }
chiamate() { grep -c -- "$1" "$FINTO/chiamate" || true; }
uguale() { [ "$1" = "$2" ] || errore "$3: $1 invece di $2"; }

caso "il worker conta anche i messaggi in lavorazione, o si spegne durante un'esportazione"
uguale "$(sed -nE "s/^ *queueLengthStrategy: '([a-z]+)'.*/\1/p" infra/app.bicep)" all "queueLengthStrategy del worker"

caso "la prova a vuoto non chiama nulla"
nuovo
lancia 0 '' deploy.sh --prova
[ ! -s "$FINTO/chiamate" ] || errore "ha chiamato: $(cat "$FINTO/chiamate")"
contiene 'farei:    az deployment group create'
contiene 'non ho chiamato Azure'
lancia 0 '' infra/elimina.sh --prova
[ ! -s "$FINTO/chiamate" ] || errore "elimina ha chiamato: $(cat "$FINTO/chiamate")"
contiene 'farei:    az group delete'

caso "senza conferma non cambia niente"
for risposta in '' no si; do
  nuovo
  lancia 0 "$risposta" deploy.sh
  contiene 'Annullato'
  senza_modifiche
done

caso "installazione da zero"
nuovo
lancia 0 SI deploy.sh
contiene 'https://api.finta.azurecontainerapps.io/v1/'
[ -f "build/foresta-$(cat "$FINTO/versione").apk" ] || errore "manca l'APK"
uguale "$(chiamate '^docker push')" 3 "immagini pubblicate"
uguale "$(cat "$FINTO/segreti/email-creatore-0")" mamma@example.com "email"
uguale "$(base64 -d < "$FINTO/segreti/chiave-sessioni" | wc -c | tr -d ' ')" 48 "byte della chiave"
grep -q '"numeroCreatori":{"value":2}' "$FINTO/parametri-app" || errore "numero dei creatori"
grep -q 'ghcr.io/famiglia-prova/foresta-api@sha256:' "$FINTO/parametri-app" || errore "immagini senza impronta"
grep -q "$(date -u +%Y-%m-01)" "$FINTO/parametri-budget" || errore "inizio del budget"

caso "la chiave non compare in nessuna uscita né riga di comando"
chiave=$(cat "$FINTO/segreti/chiave-sessioni")
if grep -qF "$chiave" "$lavoro/uscita" "$FINTO/chiamate"; then errore "chiave stampata"; fi
if grep -qF parola-finta "$lavoro/uscita" "$FINTO/chiamate"; then errore "password stampata"; fi

caso "rilanciato, tiene la chiave e non ripubblica"
: > "$FINTO/chiamate"
lancia 0 SI deploy.sh
uguale "$(cat "$FINTO/segreti/chiave-sessioni")" "$chiave" "chiave delle sessioni"
uguale "$(chiamate '^docker build ')" 0 "compilazioni"
uguale "$(chiamate 'keyvault secret set')" 0 "segreti riscritti"
uguale "$(chiamate 'foresta-budget')" 0 "budget rifatto"

caso "budget cambiato: si rifà"
echo BUDGET_MENSILE=20 >> "$FORESTA_CONFIGURAZIONE"
: > "$FINTO/chiamate"
lancia 0 SI deploy.sh --senza-apk
uguale "$(chiamate 'rest --method delete')" 1 "budget eliminato"
uguale "$(chiamate 'foresta-budget')" 1 "budget creato"

caso "l'ordine degli indirizzi non dipende dalla lingua del computer"
nuovo
echo 'EMAIL_AVVISI=ab@example.com,a-c@example.com' >> "$FORESTA_CONFIGURAZIONE"
# In italiano o in inglese il trattino non conta nell'ordine, nel codice sì.
lingua=$(locale -a | grep -Eim 1 '^(it_IT|en_US)\.utf-?8$' || echo C)
LC_ALL=$lingua lancia 0 SI deploy.sh --senza-apk
: > "$FINTO/chiamate"
LC_ALL=$lingua lancia 0 SI deploy.sh --senza-apk
uguale "$(chiamate 'foresta-budget')" 0 "budget rifatto"

caso "sottoscrizione nuova: senza budget continua, lo ripete alla fine e poi lo crea"
for combinazione in 'rest --method get|SubscriptionNotFound' 'rest --method get|NotFound' '--name foresta-budget|SubscriptionNotFound' '--name foresta-budget|NotFound'; do
  nuovo
  printf '%s\n' "${combinazione%|*}" > "$FINTO/guasto"
  echo "ERROR: {\"code\": \"DeploymentFailed\", \"details\": [{\"code\": \"${combinazione#*|}\", \"message\": \"x\"}]}" > "$FINTO/guasto-messaggio"
  lancia 0 SI deploy.sh
  uguale "$(grep -c 'BUDGET NON CREATO' "$lavoro/uscita")" 2 "avvisi sul budget"
  tail -n 1 "$lavoro/uscita" | grep -q 'BUDGET NON CREATO' || errore "il budget manca nel riepilogo"
  [ -f "build/foresta-$(cat "$FINTO/versione").apk" ] || errore "manca l'APK"
  [ ! -f "$FINTO/budget" ] || errore "il budget non doveva esserci"
  rm "$FINTO/guasto"
  lancia 0 SI deploy.sh --senza-apk
  [ -f "$FINTO/budget" ] || errore "rilanciato, il budget non si crea"
  if grep -q 'BUDGET NON CREATO' "$lavoro/uscita"; then errore "avviso di troppo"; fi
done

caso "un altro errore del budget ferma, e NotFound altrove pure"
for combinazione in 'rest --method get|RBACAccessDenied' '--name foresta-budget|RBACAccessDenied' '--name foresta-budget|ResourceGroupNotFound'; do
  nuovo
  printf '%s\n' "${combinazione%|*}" > "$FINTO/guasto"
  echo "ERROR: (${combinazione#*|}) vietato" > "$FINTO/guasto-messaggio"
  lancia 1 SI deploy.sh
  contiene "${combinazione#*|}"
  contiene 'il budget non si crea'
  uguale "$(chiamate 'foresta-app')" 0 "programmi installati"
done
nuovo
echo '--name foresta-base' > "$FINTO/guasto"
echo 'ERROR: (NotFound) x' > "$FINTO/guasto-messaggio"
lancia 1 SI deploy.sh

caso "il job non riesce: APK e riepilogo ci sono, e l'uscita è 2"
nuovo
echo Failed > "$FINTO/stato-job"
lancia 2 SI deploy.sh
uguale "$(chiamate 'containerapp job start')" 3 "tentativi del job"
uguale "$(grep -c 'IL JOB ORARIO NON HA FINITO BENE (Failed)' "$lavoro/uscita")" 2 "avvisi sul job"
contiene 'App:        build/'
[ -f "build/foresta-$(cat "$FINTO/versione").apk" ] || errore "manca l'APK"

caso "un job lento si aspetta quanto può durare, una volta sola"
nuovo
echo Running > "$FINTO/stato-job"
lancia 2 SI deploy.sh --senza-apk
uguale "$(chiamate 'containerapp job start')" 1 "tentativi del job"
uguale "$(($(chiamate 'job execution show') * 15))" "$(($(sed -nE 's/^ *replicaTimeout: ([0-9]+).*/\1/p' infra/app.bicep) + 300))" "secondi di attesa"

caso "quota non riportata: avvisa"
nuovo
touch "$FINTO/senza-quota"
lancia 0 SI deploy.sh --senza-apk
contiene 'non riporta la quota di gpt-5-mini'

caso "tutte le voci di .env.example sono accettate, e non ne manca nessuna"
nuovo
grep -E '^(REGIONE|TESTO|API)[A-Z_]*=' infra/.env.example >> "$FORESTA_CONFIGURAZIONE"
lancia 0 '' deploy.sh --prova
note=$(sed -n '/case .nome in/,/printf -v/p' infra/comuni.sh | grep -oE '[A-Z]+(_[A-Z]+)*' | sort -u)
uguale "$(sed -nE 's/^([A-Z_]+)=.*/\1/p' infra/.env.example | sort -u)" "$note" "voci di .env.example"

caso "mai una versione più vecchia"
nuovo
lancia 0 SI deploy.sh --senza-apk
git commit -q --allow-empty -m "Più nuova"
git rev-parse HEAD > "$FINTO/commit"
git reset -q --hard HEAD~1
: > "$FINTO/chiamate"
lancia 1 SI deploy.sh
contiene 'non torno indietro'
senza_modifiche
printf '%040d\n' 1 > "$FINTO/commit"
lancia 1 SI deploy.sh
contiene 'non conosce'
senza_modifiche

caso "guasto in ogni passo, poi riprende"
for guasto in 'group create --name' '--name foresta-base' '--name foresta-budget' 'keyvault secret set' '--name foresta-app --mode' 'containerapp job start'; do
  nuovo
  printf '%s\n' "$guasto" > "$FINTO/guasto"
  lancia 1 SI deploy.sh
  contiene 'Fermo'
  segreta=$(cat "$FINTO/segreti/chiave-sessioni" 2>/dev/null || true)
  rm "$FINTO/guasto"
  lancia 0 SI deploy.sh
  [ -z "$segreta" ] || uguale "$(cat "$FINTO/segreti/chiave-sessioni")" "$segreta" "chiave dopo '$guasto'"
  uguale "$(chiamate '^docker push')" 3 "pubblicazioni dopo '$guasto'"
done

caso "permessi lenti: aspetta e non riscrive la chiave"
nuovo
lancia 0 SI deploy.sh
chiave=$(cat "$FINTO/segreti/chiave-sessioni")
echo 'keyvault secret list' > "$FINTO/guasto"
echo 3 > "$FINTO/guasti-rimasti"
lancia 0 SI deploy.sh
uguale "$(cat "$FINTO/segreti/chiave-sessioni")" "$chiave" "chiave delle sessioni"
rm "$FINTO/guasti-rimasti"
lancia 1 SI deploy.sh
contiene 'Key Vault non risponde'
uguale "$(cat "$FINTO/segreti/chiave-sessioni")" "$chiave" "chiave delle sessioni"

caso "pacchetti privati: spiega, e poi non ricompila"
nuovo
touch "$FINTO/privato"
lancia 1 SI deploy.sh
contiene 'Change visibility'
rm "$FINTO/privato"
lancia 0 SI deploy.sh
uguale "$(chiamate '^docker build ')" 3 "compilazioni"

caso "un segreto nell'immagine ferma la pubblicazione"
nuovo
printf 'p\0a\0p\0a\0@\0e\0x\0a\0m\0p\0l\0e\0.\0c\0o\0m\0' > "$FINTO/app/Foresta.Api.dll"
tar -cf "$FINTO/immagine.tar" -C "$FINTO" app
lancia 1 SI deploy.sh
contiene 'non la pubblico'
uguale "$(chiamate '^docker push')" 0 "pubblicazioni"
nuovo
echo x > "$FINTO/app/google-services.json"
tar -cf "$FINTO/immagine.tar" -C "$FINTO" app
lancia 1 SI deploy.sh
contiene 'file che non devono starci'

caso "controlli che fermano prima di creare"
ferma() {
  lancia 1 SI deploy.sh
  contiene "$1"
  senza_modifiche
}
nuovo; echo 33333333-3333-3333-3333-333333333333 > "$FINTO/sottoscrizione"; ferma 'sottoscrizione attiva'
nuovo; echo 'account show' > "$FINTO/guasto"; ferma "az login"
nuovo; echo Reader > "$FINTO/ruoli"; ferma 'ruolo Owner'
nuovo; echo GlobalStandard > "$FINTO/modelli"; ferma 'zona dati UE'
nuovo; echo altro > "$FINTO/gruppo"; ferma 'non è di Foresta'
nuovo; echo 'FIREBASE_PROGETTO=foresta-prova' >> "$FORESTA_CONFIGURAZIONE"; ferma 'tutte e quattro'
nuovo; echo 'FIRMA_PASSWORD=x' >> "$FORESTA_CONFIGURAZIONE"; ferma 'non vanno segreti'
nuovo; echo 'REGIONE=eastus2' >> "$FORESTA_CONFIGURAZIONE"; ferma 'trascrizione rapida'
nuovo; touch sporco; ferma 'modifiche non salvate'; rm sporco
nuovo; FORESTA_FIRMA_PASSWORD=sbagliata ferma 'password o alias'

caso "eliminazione"
nuovo
lancia 0 SI deploy.sh
: > "$FINTO/chiamate"
for risposta in '' SI 'elimina altro'; do
  lancia 0 "$risposta" infra/elimina.sh
  contiene 'Annullato'
  senza_modifiche
done
echo 'keyvault purge' > "$FINTO/guasto"
lancia 1 'elimina foresta' infra/elimina.sh
rm "$FINTO/guasto"
lancia 0 'elimina foresta' infra/elimina.sh
[ ! -f "$FINTO/kv-cestino" ] && [ ! -f "$FINTO/ai-cestino" ] || errore "cestini non svuotati"
lancia 0 '' infra/elimina.sh
contiene "niente da eliminare"
echo altro > "$FINTO/gruppo"
: > "$FINTO/chiamate"
lancia 1 'elimina foresta' infra/elimina.sh
senza_modifiche

echo "Tutto bene."
