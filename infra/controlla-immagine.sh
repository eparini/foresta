#!/usr/bin/env bash
# Cerca segreti e dati personali in un'immagine, prima di pubblicarla. Non stampa mai ciò che trova.
#   infra/controlla-immagine.sh <immagine> [< valori vietati, uno per riga]
set -euo pipefail
export MSYS_NO_PATHCONV=1
immagine=${1:?serve il nome di un\'immagine}
vietati=()
if [ ! -t 0 ]; then
  while IFS= read -r riga || [ -n "$riga" ]; do
    riga=${riga%$'\r'}
    if [ -n "$riga" ]; then vietati+=("$riga"); fi
  done
fi

lavoro=$(mktemp -d)
contenitore=
pulisci() {
  if [ -n "$contenitore" ]; then docker rm "$contenitore" >/dev/null 2>&1 || true; fi
  rm -rf "$lavoro"
}
trap pulisci EXIT
errore() { echo "Immagine rifiutata, $immagine: $*" >&2; exit 1; }

contenitore=$(docker create "$immagine")
docker export "$contenitore" > "$lavoro/tutto.tar"
tar -tf "$lavoro/tutto.tar" > "$lavoro/nomi"
sospetti=$(grep -Ei '(^|/)(\.env[^/]*|\.git|\.azure|\.docker|\.ssh|id_rsa[^/]*|google-services\.json|secrets\.json|appsettings\.[^/]+\.json|[^/]+\.(jks|keystore|p12|pfx|key|cs|csproj))(/|$)' "$lavoro/nomi" | head -n 3 || true)
[ -z "$sospetti" ] || errore "file che non devono starci: ${sospetti//$'\n'/, }"
grep -Eq '^(\./)?app/Foresta\.[A-Za-z]+\.dll$' "$lavoro/nomi" || errore "non trovo il programma in /app"

# In una libreria .NET i testi sono in UTF-16: senza i byte nulli si cercano insieme agli altri.
mkdir "$lavoro/app"
tar -xf "$lavoro/tutto.tar" -C "$lavoro/app" app
{ find "$lavoro/app" -type f \( -name 'Foresta.*' -o -name '*.json' \) -exec cat {} +; docker image inspect "$immagine"; docker history --no-trunc --format '{{.CreatedBy}}' "$immagine"; } \
  | tr -d '\000' > "$lavoro/testi"
if LC_ALL=C grep -aEq 'PRIVATE KEY-----[^A-Za-z0-9+/]{0,4}[A-Za-z0-9+/]{40}|AccountKey=[A-Za-z0-9+/]{40}|AIza[0-9A-Za-z_-]{35}|gh[pousr]_[A-Za-z0-9]{36}|github_pat_|GOCSPX-|[?&]sig=[A-Za-z0-9%]{30}' "$lavoro/testi"; then
  errore "contiene qualcosa con la forma di una chiave"
fi
for vietato in ${vietati[@]+"${vietati[@]}"}; do
  if LC_ALL=C grep -aFiq -- "$vietato" "$lavoro/testi" "$lavoro/nomi"; then errore "contiene un valore della tua configurazione"; fi
done
