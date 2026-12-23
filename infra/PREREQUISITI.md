# Passaggi manuali, una volta sola

Nessun segreto va nel repository. Il client secret di Google non serve: il backend verifica solo il token di identità.

## 1. Firebase

Progetto `foresta-ab7dd`, app Android `app.foresta.famiglia`.

Scaricare `google-services.json` dalle impostazioni del progetto e metterlo in `android/app/`. È escluso da Git. Senza, l'app compila ma non riceve notifiche.

## 2. Accesso con Google

Servono due client OAuth nello stesso progetto Google Cloud.

| Tipo | A cosa serve | Dove si usa |
|---|---|---|
| Applicazione web | Destinatario (`aud`) del token | `Google:ClientId` in `backend/src/Foresta.Api/appsettings.json` e `foresta.googleServerClientId` in `android/gradle.properties` |
| Android | Autorizza l'APK, riconosciuto da pacchetto e SHA-1 | Solo nella console Google: non va copiato nel codice |

Il client Android si crea con pacchetto `app.foresta.famiglia` e SHA-1 della chiave che firma l'APK. Ogni chiave ha bisogno del suo client: una per ogni computer di sviluppo e una per il rilascio.

SHA-1 della chiave di debug del computer in uso:

```
keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android
```

## 3. Chiave di firma per il rilascio

Da creare nella fase 5. Va conservata fuori dal repository, con una copia di sicurezza: se si perde, l'app installata non si può più aggiornare.
