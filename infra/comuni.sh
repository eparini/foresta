# shellcheck shell=bash
# Funzioni comuni a deploy.sh e infra/elimina.sh. Si carica con "source", non si lancia.

# In Git Bash niente conversione di /subscriptions/… in un percorso di Windows; i percorsi veri passano da percorso().
export MSYS_NO_PATHCONV=1
export AZURE_CORE_ONLY_SHOW_ERRORS=true AZURE_CORE_COLLECT_TELEMETRY=false

prova=no
# shellcheck disable=SC2034 # Lo legge chi carica questo file, se si ferma.
passo="l'inizio"

titolo() {
  # shellcheck disable=SC2034
  passo=$1
  printf '\n== %s\n' "$1"
}
dico() { printf '   %s\n' "$*"; }
avviso() { printf ' ! %s\n' "$*" >&2; }
fermo() { printf '\n## Fermo: %s\n' "$*" >&2; exit 1; }

percorso() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }

# leggi <risposta in prova> <argomenti di az…>: una lettura, che in prova non parte.
leggi() {
  local finta=$1
  shift
  if [ "$prova" = si ]; then
    printf '   [prova] leggerei: az %s\n' "$*" >&2
    printf '%s' "$finta"
    return 0
  fi
  local risposta
  risposta=$(az "$@" --output tsv) || return 1
  printf '%s' "${risposta//$'\r'/}"
}

# scrivi <argomenti di az…>: una modifica. In prova si mostra soltanto.
scrivi() {
  if [ "$prova" = si ]; then
    printf '   [prova] farei:    az %s\n' "$*"
    return 0
  fi
  az "$@" --output none
}

# Righe NOME=valore, mai eseguite come codice.
configurazione() {
  local file=$1 riga nome valore numero=0
  [ -f "$file" ] || fermo "manca $file: copia infra/.env.example e compila le voci (infra/PREREQUISITI.md)"
  while IFS= read -r riga || [ -n "$riga" ]; do
    numero=$((numero + 1))
    riga=${riga%$'\r'}
    [[ $riga =~ ^[[:space:]]*(#|$) ]] && continue
    [[ $riga =~ ^([A-Z_]+)=(.*)$ ]] || fermo "$file, riga $numero: serve NOME=valore"
    nome=${BASH_REMATCH[1]} valore=${BASH_REMATCH[2]}
    valore="${valore#"${valore%%[![:space:]]*}"}"
    valore="${valore%"${valore##*[![:space:]]}"}"
    case $nome in
      SOTTOSCRIZIONE | REGIONE | REGIONE_SPEECH | REGIONE_OCR | GRUPPO | EMAIL_CREATORI | EMAIL_AVVISI | BUDGET_MENSILE | TESTO_ITALIANO | API_SEMPRE_ACCESA \
        | FIREBASE_PROGETTO | FIREBASE_RISORSA | FIREBASE_PROVIDER | FIREBASE_ACCOUNT | FIRMA_FILE | FIRMA_ALIAS) printf -v "$nome" '%s' "$valore" ;;
      *PASSWORD* | *CHIAVE* | *SEGRET*) fermo "$file, riga $numero: qui non vanno segreti" ;;
      *) fermo "$file, riga $numero: voce $nome sconosciuta" ;;
    esac
  done < "$file"
}

accesso_azure() {
  [[ ${SOTTOSCRIZIONE:-} =~ ^[0-9a-fA-F-]{36}$ ]] || fermo "SOTTOSCRIZIONE in infra/.env non è un identificativo valido"
  local attuale
  attuale=$(leggi "$SOTTOSCRIZIONE" account show --query id 2>/dev/null) || fermo "non sei entrato in Azure: lancia 'az login'"
  [ "${attuale,,}" = "${SOTTOSCRIZIONE,,}" ] \
    || fermo "la sottoscrizione attiva non è quella di infra/.env: lancia 'az account set --subscription <SOTTOSCRIZIONE>'"
}

# Il gruppo deve essere di Foresta: mai toccare risorse di altri. Stampa si, no o altro.
stato_gruppo() {
  local esiste etichetta
  esiste=$(leggi "${1:-false}" group exists --name "$GRUPPO") || return 1
  [ "$esiste" = true ] || { printf no; return 0; }
  etichetta=$(leggi foresta group show --name "$GRUPPO" --query "tags.app || ''") || return 1
  if [ "$etichetta" = foresta ]; then printf si; else printf altro; fi
}
