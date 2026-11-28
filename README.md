# Noa TV

Lecteur IPTV privé pour Android TV (abonnement Xtream Codes).

## Fonctions

- Écran de lancement « Bonjour Noa Wasem »
- **Accueil plein écran** : la chaîne sélectionnée joue en fond, sans le son
- **Direct** : catégories, chaînes avec l'émission en cours, aperçu vidéo
- **Guide TV** en grille (gauche/droite = émissions, haut/bas = chaînes)
- **Replay** des émissions passées (chaînes qui le proposent)
- **Films** et **Séries** : fiches, saisons, reprise là où tu t'es arrêté, épisode suivant automatique
- **Lecteur** Media3 (ExoPlayer) : HLS, TS, MP4, MKV, langue audio, sous-titres, format d'image
- **Stabilité** : grosse mémoire tampon pour les films, reconnexion automatique, bascule HLS/TS, reprise dès que le réseau revient, une seule connexion à la fois vers le serveur

## Télécommande

| Où | Touche | Action |
|---|---|---|
| Partout | Retour | Revenir en arrière / barre d'onglets |
| Listes | Appui long sur OK | Ajouter ou retirer des favoris |
| Direct plein écran | Haut / Bas, CH+ / CH− | Chaîne précédente / suivante |
| Direct plein écran | Gauche | Liste des chaînes |
| Direct plein écran | Chiffres | Aller à la chaîne n° |
| Films, séries, replay | Gauche / Droite | Reculer / avancer (maintenir pour aller plus vite) |
| Films, séries, replay | OK | Pause / lecture |
| Lecteur | Appui long sur OK ou Menu | Options : langue, sous-titres, format, favoris |

## Compilation

Chaque envoi sur `main` lance GitHub Actions, qui produit `NoaTV.apk` :
onglet **Actions** (fichier joint au build) ou **Releases → latest**.

Les identifiants Xtream sont lus, dans cet ordre :
1. secrets GitHub `XT_URL`, `XT_USER`, `XT_PASS` (Settings → Secrets and variables → Actions) ;
2. sinon le fichier `secrets.properties` à la racine.

Ils sont aussi modifiables dans l'app : **Réglages → Identifiants IPTV**.

En local : ouvrir le dossier dans Android Studio puis *Build → Build APK(s)*.
