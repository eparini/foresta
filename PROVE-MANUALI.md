# Prove manuali sul telefono

Si fanno tutte insieme alla fine degli sviluppi. Ogni fase aggiunge qui ciò che le prove automatiche non possono coprire. Usare solo documenti di prova.

**Preparazione:** telefono collegato via USB con debug attivo, server e worker accesi sul computer, `adb reverse tcp:8080 tcp:8080` e `adb reverse tcp:11000 tcp:11000`, app compilata con `-Pforesta.indirizzoApi=http://localhost:8080/v1/`.

## Già riuscite il 24 dicembre 2026 (Galaxy S24, Android 17)

- [x] Accesso con Google e creazione della famiglia (F-NUC-01)
- [x] Foto e PDF da "Foto o file" (F-ACQ-01)
- [x] Scansione di una pagina con la fotocamera: 0,64 MB (F-ACQ-07)
- [x] Immagine condivisa da un'altra app (F-ACQ-01)
- [x] Anteprime create dal server, contenuto spostato nel cestino (F-SEZ-04)

## Fase 1

- [ ] Scansione di 2 o 3 pagine: un solo PDF, leggibile (F-ACQ-07)
- [ ] Scansione di 20 pagine a colori: peso del PDF, limite di 50 MB (F-ACQ-07)
- [ ] PDF condiviso da un'altra app: il pannello sta sopra e si chiude da solo (F-ACQ-11)
- [ ] Stesso PDF condiviso due volte: "C'è già", con le due scelte e lo sblocco (F-ACQ-10)
- [ ] Cavo staccato durante l'invio, app chiusa, cavo ricollegato: il file parte da solo (F-ACQ-08, F-ACQ-13)
- [ ] Rotazione del telefono con la richiesta di sblocco aperta (F-ACQ-10)
- [ ] Invito a un secondo account e accesso da un altro telefono (F-NUC-03)
- [ ] TalkBack con la voce in Aggiungi, scanner e pannello Condividi
- [ ] "Accesso annullato" al primo tentativo con Google: capire se ricapita e perché
- [ ] Una bolletta vera catalogata nella sezione giusta, con l'AI vera (richiede le risorse Azure)

## Fase 2

- [ ] Domande 1, 3 e 5 di SPEC 4.5 con l'AI vera (richiede le risorse Azure)
- [ ] Domanda a voce (F-CHA-07)
- [ ] App chiusa mentre la risposta arriva: riaprendola la risposta c'è (F-CHA-02)
