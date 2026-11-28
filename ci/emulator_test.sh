#!/usr/bin/env bash
# Parcours complet de l'app sur une TV Android virtuelle, piloté comme à la télécommande.
# Captures d'écran à chaque étape, détection des plantages, puis test "monkey" (appuis au hasard).
set -u
OUT="${OUT:-test-out}"
PKG=ch.ilyas.iptvtv
mkdir -p "$OUT/screens"
: > "$OUT/summary.txt"
step=0

log()   { echo "$(date +%T) $*" | tee -a "$OUT/steps.txt"; }
shot()  { step=$((step+1)); local n; n=$(printf "%02d_%s" "$step" "$1"); adb exec-out screencap -p > "$OUT/screens/$n.png"; log "capture $n"; }
key()   { for k in "$@"; do adb shell input keyevent "KEYCODE_$k"; sleep 0.8; done; }
longok(){ adb shell input keyevent --longpress KEYCODE_DPAD_CENTER; sleep 1.5; }
alive() { adb shell pidof "$PKG" >/dev/null 2>&1; }
crashcheck() {
  adb logcat -d -b crash > "$OUT/crash_$1.txt" 2>/dev/null
  if grep -q "$PKG" "$OUT/crash_$1.txt"; then echo "PLANTAGE pendant : $1" >> "$OUT/summary.txt"; log "PLANTAGE ($1)"; fi
  adb logcat -d | grep -E "ANR in $PKG" >> "$OUT/summary.txt" || true
}
start_app() { adb shell am start -W -n "$PKG/.ui.SplashActivity" >/dev/null; }

adb wait-for-device
adb shell settings put global stay_on_while_plugged_in 7
adb shell input keyevent KEYCODE_WAKEUP

# ======================= 1. Faux serveur (toutes les fonctions) =======================
adb install -r app-mock.apk | tail -1
adb logcat -c; adb logcat -b crash -c
start_app; sleep 1.5; shot lancement_bonjour
sleep 9;   shot accueil
sleep 6;   shot accueil_apercu_video
key DPAD_RIGHT; sleep 4; shot accueil_tuile_suivante
key DPAD_DOWN;  sleep 2; shot accueil_rangee_suivante
key DPAD_UP

# --- Lecteur en direct depuis l'accueil
key DPAD_CENTER; sleep 10; shot direct_plein_ecran
key DPAD_DOWN;   sleep 8;  shot direct_zapping
key DPAD_LEFT;   sleep 2;  shot direct_liste_chaines
key BACK
longok;                    shot direct_options
key BACK
key BACK;        sleep 3;  shot retour_accueil
crashcheck accueil_direct

# --- Onglet Direct
key DPAD_UP DPAD_UP DPAD_UP DPAD_RIGHT; sleep 3; shot onglet_direct
key DPAD_DOWN; sleep 6; shot direct_apercu
key DPAD_LEFT; sleep 1; key DPAD_DOWN DPAD_DOWN; sleep 2; shot direct_autre_categorie
key DPAD_RIGHT; sleep 5; shot direct_chaines_categorie
key BACK BACK

# --- Guide TV
key DPAD_RIGHT; sleep 4; key DPAD_DOWN; sleep 5; shot guide
key DPAD_RIGHT DPAD_RIGHT DPAD_DOWN; sleep 2; shot guide_navigation
key DPAD_LEFT DPAD_LEFT DPAD_LEFT DPAD_LEFT DPAD_LEFT; sleep 2; shot guide_passe
key DPAD_CENTER; sleep 9; shot guide_ok_sur_emission_passee
key BACK; sleep 2
key BACK BACK

# --- Replay
key DPAD_RIGHT; sleep 4; key DPAD_DOWN; sleep 5; shot replay
key DPAD_RIGHT; sleep 1; key DPAD_RIGHT; sleep 2; shot replay_emissions
key DPAD_CENTER; sleep 10; shot replay_lecture
key BACK; sleep 3
key BACK BACK BACK
crashcheck direct_guide_replay

# Repart d'un état connu : relance l'app et se place sur l'onglet n°$1 (0 = Accueil).
goto_tab() {
  adb shell am force-stop "$PKG"; sleep 1; start_app; sleep 11
  key DPAD_UP DPAD_UP
  for i in $(seq 1 "$1"); do key DPAD_RIGHT; done
  sleep 3
}

# --- Films
goto_tab 4; shot films
key DPAD_DOWN; sleep 2; key DPAD_RIGHT; sleep 1; shot films_grille
key DPAD_CENTER; sleep 5; shot fiche_film
key DPAD_CENTER; sleep 10; shot film_lecture
key DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT; sleep 3; shot film_avance_rapide
key DPAD_CENTER; sleep 2; shot film_pause
longok; shot film_options
key BACK
key DPAD_CENTER; sleep 3
key BACK; sleep 3; shot retour_fiche_film
crashcheck films

# --- Favoris films : appui long sur une affiche puis catégorie "★ Favoris"
goto_tab 4
key DPAD_DOWN; sleep 2                # grille de la 1re catégorie ("En cours")
key DPAD_LEFT; sleep 1                # liste des catégories, sur "En cours"
key DPAD_DOWN; sleep 3                # "Action"
key DPAD_RIGHT; sleep 2; key DPAD_RIGHT; sleep 1
longok; sleep 2; shot films_favori_ajoute
key DPAD_LEFT; key DPAD_LEFT; sleep 1 # retour aux catégories
key DPAD_UP; sleep 3; shot films_categorie_favoris
key DPAD_RIGHT; sleep 2; shot films_favoris_grille
crashcheck favoris

# --- Séries
goto_tab 5; shot series
key DPAD_DOWN; sleep 2; key DPAD_CENTER; sleep 6; shot fiche_serie
key DPAD_DOWN; sleep 1; shot serie_onglet_saison
key DPAD_RIGHT; sleep 2; shot serie_saison2
key DPAD_DOWN DPAD_DOWN; sleep 1; shot serie_episodes
key DPAD_CENTER; sleep 12; shot episode_lecture
# Son Dolby AC3 de l'épisode : un décodeur audio doit démarrer (TV ou FFmpeg)
adb logcat -d | grep -iE "audioDecoderInitialized|audioInputFormat|ffmpeg" | tail -n 20 > "$OUT/audio_episode.txt"
if grep -qi "audioDecoderInitialized" "$OUT/audio_episode.txt"; then log "son épisode AC3 : décodeur audio OK"
else echo "SON : aucun décodeur audio pour l'épisode AC3" >> "$OUT/summary.txt"; log "son épisode AC3 : PAS de décodeur"; fi
# Fin d'épisode : avance jusqu'au générique, le panneau apparaît puis la suite démarre seule
for i in $(seq 1 33); do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.4; done
sleep 6;  shot episode_panneau_suivant
sleep 14; shot episode_suivant_auto
# Bouton de la barre : Bas pour le sélectionner, OK pour lancer l'épisode d'après
key DPAD_UP; sleep 1; key DPAD_DOWN; sleep 1; shot episode_bouton_suivant_selectionne
key DPAD_CENTER; sleep 8; shot episode_suivant_bouton
key BACK; sleep 3; shot retour_fiche_serie
crashcheck series

# --- Recherche
goto_tab 6; shot recherche
key DPAD_DOWN; sleep 1
adb shell input text "film"; sleep 4; shot recherche_film
adb shell input keyevent KEYCODE_ENTER; sleep 2; shot recherche_resultat_selectionne
key DPAD_CENTER; sleep 5; shot recherche_ouvre_fiche
key BACK; sleep 2
key BACK; sleep 1      # retour au champ de recherche
adb shell input keyevent KEYCODE_MOVE_END
for i in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DEL; done
adb shell input text "serie"; sleep 3
adb shell input keyevent KEYCODE_ENTER; sleep 2; shot recherche_serie
longok; sleep 1; shot recherche_favori_appui_long
crashcheck recherche

# --- Chaîne refusée par le serveur (403) : message clair, pas d'acharnement
goto_tab 6; key DPAD_DOWN; sleep 1
adb shell input text "refus"; sleep 3
adb shell input keyevent KEYCODE_ENTER; sleep 2; shot recherche_chaine_refus
key DPAD_CENTER
sleep 40; shot chaine_refusee_message_erreur
key BACK; sleep 2

# --- Chaîne qui coupe toutes les 6 s : reconnexion automatique
goto_tab 6; key DPAD_DOWN; sleep 1
adb shell input text "coupure"; sleep 3
adb shell input keyevent KEYCODE_ENTER; sleep 2; key DPAD_CENTER
sleep 9;  shot chaine_coupure_9s
sleep 12; shot chaine_coupure_21s
key BACK; sleep 2
crashcheck pannes

# ======================= 2. Monkey : 1200 appuis au hasard =======================
adb shell am force-stop "$PKG"; sleep 1; start_app; sleep 10
adb shell monkey -p "$PKG" -s 4242 --throttle 220 \
  --pct-touch 0 --pct-motion 0 --pct-pinchzoom 0 --pct-trackball 0 --pct-rotation 0 --pct-flip 0 \
  --pct-anyevent 0 --pct-nav 60 --pct-majornav 40 --pct-syskeys 0 --pct-appswitch 0 \
  -v 1200 > "$OUT/monkey.txt" 2>&1
grep -E "CRASH|NOT RESPONDING|Monkey aborted" "$OUT/monkey.txt" >> "$OUT/summary.txt" || true
sleep 2; shot apres_monkey
crashcheck monkey

# Journal de l'app (lecteur, réseau, erreurs)
adb logcat -d | grep -E "ch\.ilyas|ExoPlayer|AndroidRuntime|MediaCodec|PlaybackException" | tail -n 1500 > "$OUT/logcat_app.txt"

# ======================= 3. Vrai serveur : lancement uniquement =======================
if [ -f app-real.apk ]; then
  adb shell pm clear "$PKG" >/dev/null
  adb install -r app-real.apk | tail -1
  adb logcat -c; adb logcat -b crash -c
  start_app; sleep 25; shot vrai_serveur_accueil
  key DPAD_UP DPAD_UP DPAD_RIGHT; sleep 3; key DPAD_DOWN; sleep 8; shot vrai_serveur_direct
  crashcheck vrai_serveur
  adb logcat -d | grep -E "ch\.ilyas|AndroidRuntime|PlaybackException" | tail -n 300 > "$OUT/logcat_reel.txt"
  adb shell am force-stop "$PKG"   # libère tout de suite la connexion à l'abonnement
fi

# Rapports détaillés de blocage (ANR) d'Android, s'il y en a eu
if grep -q "ANR" "$OUT/summary.txt"; then
  adb root >/dev/null 2>&1; sleep 3
  adb pull /data/anr "$OUT/anr" >/dev/null 2>&1 || true
  ls -la "$OUT/anr" >> "$OUT/steps.txt" 2>/dev/null || true
fi
[ -s "$OUT/summary.txt" ] || echo "Aucun plantage détecté." > "$OUT/summary.txt"
log "fin du parcours"
