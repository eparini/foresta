# syntax=docker/dockerfile:1.20

# Immagini di API, worker e job, dalla cartella principale:
#   docker build -f infra/immagini/Dockerfile --target api backend
# Ubuntu "chiseled" con glibc, che serve a PDFium: niente shell, niente gestore di pacchetti, utente non root.
# "extra" aggiunge ICU e i fusi orari: il codice usa l'italiano e l'ora di Roma.
# Per aggiornare .NET si cambiano insieme versione e impronta.
FROM mcr.microsoft.com/dotnet/sdk:10.0.405-noble@sha256:20ea3ff66cb468380b277c332b64cf816a385e44179a11f43fbd9385de4b0f60 AS compila
ENV DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_NOLOGO=1
WORKDIR /codice
COPY . .
# Le stesse versioni dei pacchetti provate in CI, o la compilazione si ferma.
RUN --mount=type=cache,id=foresta-nuget,target=/root/.nuget/packages \
    for progetto in Api Worker Jobs; do dotnet restore "src/Foresta.$progetto" --locked-mode || exit 1; done
ARG VERSIONE=0.0.0
# Restano solo le librerie native di Linux x64: gli altri sistemi peserebbero decine di MB.
RUN --mount=type=cache,id=foresta-nuget,target=/root/.nuget/packages \
    for progetto in Api Worker Jobs; do \
      dotnet publish "src/Foresta.$progetto" -c Release --no-restore -p:Version="$VERSIONE" -p:DebugType=none -o "/pronto/$progetto" || exit 1; \
      if [ -d "/pronto/$progetto/runtimes" ]; then \
        find "/pronto/$progetto/runtimes" -mindepth 1 -maxdepth 1 ! -name linux ! -name linux-x64 ! -name unix -exec rm -r {} +; \
      fi; \
    done

FROM mcr.microsoft.com/dotnet/aspnet:10.0.16-noble-chiseled-extra@sha256:d423e62cc92855b5bfcd0ddde7d03d11731d5e689ec82f7e93a1756302a400a8 AS api
ENV DOTNET_EnableDiagnostics=0
WORKDIR /app
COPY --from=compila /pronto/Api .
USER $APP_UID
EXPOSE 8080
ENTRYPOINT ["./Foresta.Api"]

FROM mcr.microsoft.com/dotnet/runtime:10.0.16-noble-chiseled-extra@sha256:9f6e8a4538c9480e1b8c5708ca42ab7396bfee0f7cbe4b823573b6280998a817 AS senza-web
ENV DOTNET_EnableDiagnostics=0
WORKDIR /app
USER $APP_UID

FROM senza-web AS worker
COPY --from=compila /pronto/Worker .
ENTRYPOINT ["./Foresta.Worker"]

FROM senza-web AS job
COPY --from=compila /pronto/Jobs .
ENTRYPOINT ["./Foresta.Jobs"]
