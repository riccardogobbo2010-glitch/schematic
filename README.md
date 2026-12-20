# SchemBuilder (Fabric 1.21.11, client-side)

Costruisce una schematica: rompe i blocchi che occupano lo spazio, compra i materiali mancanti
all'asta scegliendo l'offerta con il prezzo unitario piu' basso, e piazza i blocchi strato per strato.
Interrompibile in qualsiasi momento.

NON include nessun sistema per aggirare anticheat. Usalo solo dove le automazioni sono permesse
(singleplayer, server tuo, server che le consente esplicitamente). Su server pubblici puo' causare ban.

## Compilare
Servono JDK 21 e una Gradle recente (Loom 1.14 richiede Gradle 9.x: `gradle wrapper --gradle-version latest`).
Versioni in `gradle.properties` (Yarn 1.21.11+build.3, Loader 0.18.1, Fabric API 0.139.5+1.21.11): se Gradle
non le trova, usa quelle consigliate su fabricmc.net/develop. Yarn esiste ancora per 1.21.11 (ultima versione).

    gradle build

Il jar e' in `build/libs/schembuilder-1.1.0.jar`. Mettilo in `mods/` con Fabric Loader e Fabric API per 1.21.11.

## Uso
Premi **G** (o `/schem gui`) per aprire la GUI: trascina un file `.litematic` / `.schem` nella finestra del gioco,
oppure "Sfoglia...", oppure scegli dalla lista. I file vengono copiati in `.minecraft/schematics/`.
Da GUI: Materiali, AVVIA, STOP.

    /schem gui                     apre la GUI (tasto G)
    /schem load casa.litematic     carica
    /schem materials               cosa manca (rispetto alla tua posizione)
    /schem start                   avvia: l'angolo (0,0,0) della schematica e' dove stai in piedi
    /schem stop                    ferma (oppure tasto K, rimappabile nei controlli)
    /schem status

## Config (`config/schembuilder.json`)
- `tickDelay`: tick tra un'azione e l'altra
- `ahCommand`: comando asta (es. `ah`); aggiunge il nome dell'oggetto
- `priceRegex`: regex sul lore degli oggetti in asta (gruppo 1 = prezzo, K/M/B ok)
- `confirmItem`: oggetto da cliccare per confermare l'acquisto ("" se non c'e' conferma)
- `maxUnitPrice`, `budget`: limiti di sicurezza sulla spesa
- `buyBatch`: massimo oggetti per ordine

Il layout dell'asta cambia da server a server: `priceRegex` e `confirmItem` vanno adattati guardando
il lore reale e la schermata di conferma. Non e' stato testato su DonutSMP.

## Limiti della v1
- Non e' stato compilato ne' testato in gioco: possibili piccoli aggiustamenti alle API (mappings Yarn).
- Importa solo il tipo di blocco, non rotazioni/stati (scale, porte, mezzi blocchi).
- Nessun pathfinding: devi restare vicino alla zona (raggio ~4.5 blocchi).
- L'asta legge solo la prima pagina e non cambia ordinamento.
