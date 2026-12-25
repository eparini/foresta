#!/usr/bin/env bash
# Prova le immagini già compilate, senza rete verso Azure: lettura dei file, anteprime, avvio con le variabili del deploy.
#   infra/prove/immagini.sh <api> <worker> <job>
set -euo pipefail
export MSYS_NO_PATHCONV=1
qui=$(cd "$(dirname "$0")" && pwd)
api=${1:?} worker=${2:?} job=${3:?}
lavoro=$(mktemp -d)
contenitori=()
pulisci() {
  if [ ${#contenitori[@]} -gt 0 ]; then docker rm -f "${contenitori[@]}" >/dev/null 2>&1 || true; fi
  rm -rf "$lavoro"
}
trap pulisci EXIT
errore() { echo "NO  $*" >&2; exit 1; }
bene() { echo "ok  $*"; }

for immagine in "$api" "$worker" "$job"; do
  utente=$(docker image inspect -f '{{.Config.User}}' "$immagine")
  [[ $utente =~ ^[1-9][0-9]*$ ]] || errore "$immagine parte come '$utente': serve un utente non root"
done
bene "utente non root"

# Un PDF vero di una pagina, con testo. Lo stesso processo figlio che usa il worker, con gli stessi argomenti.
pdf() {
  local flusso='BT /F1 24 Tf 60 700 Td (Bolletta di prova 84,30 EUR) Tj ET'
  local oggetti=(
    '<</Type/Catalog/Pages 2 0 R>>'
    '<</Type/Pages/Kids[3 0 R]/Count 1>>'
    '<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>'
    "<</Length ${#flusso}>>stream
$flusso
endstream"
    '<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>')
  local testo='%PDF-1.4
' posizioni=() i
  for i in "${!oggetti[@]}"; do
    posizioni+=("${#testo}")
    testo+="$((i + 1)) 0 obj
${oggetti[i]}
endobj
"
  done
  local indice=${#testo}
  testo+="xref
0 6
0000000000 65535 f 
"
  for i in "${posizioni[@]}"; do testo+=$(printf '%010d 00000 n ' "$i")$'\n'; done
  testo+="trailer<</Size 6/Root 1 0 R>>
startxref
$indice
%%EOF"
  printf '%s' "$testo"
}
figlio() { timeout 90 docker run --rm -i --network none --memory 2g "$worker" "$1" "$2" 1 60000 805306368; }

pdf > "$lavoro/prova.pdf"
figlio leggi-testo application/pdf < "$lavoro/prova.pdf" > "$lavoro/testo" || errore "lettura del PDF"
grep -aq 'Bolletta di prova 84,30' "$lavoro/testo" || errore "testo del PDF non trovato"
bene "testo di un PDF"
# Il primo byte è '>', poi il JPEG.
figlio crea-anteprima application/pdf < "$lavoro/prova.pdf" > "$lavoro/anteprima" || errore "anteprima del PDF"
[ "$(head -c 4 "$lavoro/anteprima" | od -An -tx1 | tr -d ' \n')" = 3effd8ff ] || errore "l'anteprima del PDF non è un JPEG"
bene "anteprima di un PDF, $(wc -c < "$lavoro/anteprima" | tr -d ' ') byte"
tail -c +2 "$lavoro/anteprima" > "$lavoro/foto.jpg"
figlio crea-anteprima image/jpeg < "$lavoro/foto.jpg" > "$lavoro/anteprima" || errore "anteprima di un JPEG"
[ "$(head -c 4 "$lavoro/anteprima" | od -An -tx1 | tr -d ' \n')" = 3effd8ff ] || errore "l'anteprima della foto non è un JPEG"
bene "anteprima di una foto"

# Le variabili hanno i nomi di app.bicep; i valori sono finti e nessun indirizzo esiste.
variabili() { sed -e 's/#.*//' -e '/^$/d' "$qui/variabili.txt" | tr -d '\r'; }
# shellcheck disable=SC2016 # In app.bicep c'è scritto proprio ${ruolo}.
while IFS='=' read -r nome _; do
  grep -qF "$(sed -E 's/^Ai__(Estrazione|Visione)__/Ai__${ruolo}__/; s/__EmailCreatori__0$/__EmailCreatori__${i}/' <<< "$nome")" "$qui/../app.bicep" \
    || errore "$nome non è in app.bicep"
done < <(variabili)
variabili > "$lavoro/variabili"
avvia() {
  local id
  id=$(docker run -d --label foresta.prova=infra --env-file "$(percorso "$lavoro/variabili")" "${@:2}" "$1")
  contenitori+=("$id")
  ultimo=$id
}
percorso() { if command -v cygpath >/dev/null; then cygpath -m "$1"; else echo "$1"; fi; }

avvia "$api" -p 127.0.0.1::8080
porta=$(docker port "$ultimo" 8080 | head -n 1 | sed 's/.*://' | tr -d '\r')
for _ in $(seq 30); do risposta=$(curl -s -m 2 "http://127.0.0.1:$porta/v1/salute" || true); [ -n "$risposta" ] && break; sleep 1; done
[[ $risposta == *'"stato":"attivo"'* ]] || { docker logs "$ultimo" >&2; errore "l'API non risponde"; }
[ "$(curl -s -m 5 -o /dev/null -w '%{http_code}' "http://127.0.0.1:$porta/v1/famiglia")" = 401 ] || errore "senza sessione l'API deve rispondere 401"
bene "API in produzione: $risposta"

# Il worker legge tutta la configurazione all'avvio: resta acceso solo se è completa.
avvia "$worker"
sleep 12
[ "$(docker inspect -f '{{.State.Running}}' "$ultimo")" = true ] || { docker logs "$ultimo" >&2; errore "il worker si è fermato"; }
bene "worker in produzione"

# Il job legge la configurazione, poi si ferma perché il database non c'è. Senza configurazione si fermerebbe prima.
avvia "$job"
sleep 8
docker logs "$ultimo" > "$lavoro/job" 2>&1
if grep -Eq 'in configurazione|fornitore valido|Could not load' "$lavoro/job"; then cat "$lavoro/job" >&2; errore "configurazione del job"; fi
bene "job in produzione"
