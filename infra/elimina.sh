#!/usr/bin/env bash
# Elimina da Azure tutto ciò che deploy.sh ha creato, dati della famiglia compresi. Non si torna indietro.
#   infra/elimina.sh           chiede di scrivere una frase
#   infra/elimina.sh --prova   mostra che cosa farebbe, senza chiamare Azure
set -Eeuo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
# shellcheck source=infra/comuni.sh
source infra/comuni.sh
case ${1:-} in
  --prova) prova=si ;;
  '') ;;
  *) fermo "opzione sconosciuta: $1" ;;
esac
trap 'printf "\n## Fermo durante: %s. Rilancia infra/elimina.sh: riprende.\n" "$passo" >&2' ERR

titolo "Controlli"
GRUPPO=foresta
configurazione "${FORESTA_CONFIGURAZIONE:-infra/.env}"
command -v az >/dev/null || fermo "manca az"
accesso_azure
gruppo=$(stato_gruppo true) || fermo "non riesco a leggere il gruppo $GRUPPO"
[ "$gruppo" != altro ] || fermo "il gruppo $GRUPPO non è di Foresta: non lo tocco"

# Key Vault e servizi AI eliminati restano nel cestino di Azure e ne occupano il nome: impedirebbero una nuova installazione.
gruppo_id="/subscriptions/$SOTTOSCRIZIONE/resourceGroups/$GRUPPO/"
minuscolo=${gruppo_id,,}
nel_cestino() {
  depositi=$(leggi '' keyvault list-deleted --resource-type vault --query "[].[name, properties.vaultId]" | awk -F'\t' -v g="$minuscolo" 'index(tolower($2), g) == 1 { print $1 }')
  servizi=$(leggi '' cognitiveservices account list-deleted --query "[].[name, location, id]" | awk -F'\t' -v g="/resourcegroups/${GRUPPO,,}/" 'index(tolower($3), g) && $1 ~ /^foresta-(openai|ocr|speech)-/ { print $1 " " $2 }')
}
if [ "$gruppo" = no ]; then
  nel_cestino
  if [ -z "$depositi$servizi" ]; then dico "non c'è niente da eliminare"; exit 0; fi
  dico "il gruppo non c'è più: restano da svuotare i cestini di Azure"
else
  titolo "Che cosa sparisce"
  leggi '' resource list --resource-group "$GRUPPO" --query "[].[type, name]" | sed 's/^/   /'
  cat <<AVVISO

   Con queste risorse spariscono TUTTI i documenti, le conversazioni, i pagamenti e i calendari della famiglia.
   Se vuoi tenerli, prima esportali dall'app: Impostazioni, Esportazione.
   Restano le immagini su GitHub, il progetto Firebase e l'app sui telefoni.
AVVISO
fi

frase="elimina $GRUPPO"
if [ "$prova" = si ]; then
  dico "[prova] qui chiederei di scrivere: $frase"
else
  risposta=
  read -rp $'\n   Per eliminare per sempre scrivi "'"$frase"$'": ' risposta || true
  [ "$risposta" = "$frase" ] || { printf '\n   Annullato: non ho eliminato niente.\n'; exit 0; }
fi

if [ "$gruppo" = si ]; then
  titolo "Elimino il gruppo $GRUPPO: servono alcuni minuti"
  scrivi group delete --name "$GRUPPO" --yes
  nel_cestino
fi
titolo "Svuoto i cestini di Azure"
for deposito in $depositi; do scrivi keyvault purge --name "$deposito"; done
while read -r nome posto; do
  [ -z "$nome" ] || scrivi cognitiveservices account purge --name "$nome" --location "$posto" --resource-group "$GRUPPO"
done <<< "$servizi"
printf '\n   %s\n' "$([ "$prova" = si ] && echo "Prova finita: non ho chiamato Azure." || echo "Eliminato. Cosmos DB conserva per 7 giorni una copia di sicurezza, che poi scade da sola.")"
