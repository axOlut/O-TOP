# O'TOP — la tontine digitale

Confiance, transparence et suivi en temps réel pour tous les membres d'une tontine.
O'TOP **ne garde jamais l'argent** : les cotisations passent directement d'un membre à l'autre par Mobile Money.
O'TOP enregistre, prouve (reçus vérifiables, journal infalsifiable) et rappelle.

- `app/` : application Android (Kotlin, Jetpack Compose), compilée sur GitHub (Actions) → APK dans « Releases ».
- `web/` : version web installable (iPhone, ordinateur), publiée par Cloudflare Pages.
- `server/worker.js` : serveur Cloudflare Worker + base D1 (mêmes données pour Android et web).
- `tools/strings.py` : tous les textes (français, anglais) pour le web et Android.

Par axOlut.
