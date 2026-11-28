#!/usr/bin/env bash
# Génère les vidéos et images de test pour le faux serveur.
set -euo pipefail
D="${1:-media}"
mkdir -p "$D/hls" "$D/img"
# Direct : 4 min, 640x360, image test + bip, ~1 Mb/s, une image clé par seconde
ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=640x360:rate=25" -f lavfi -i "sine=frequency=440:beep_factor=4" \
  -t 240 -c:v libx264 -preset ultrafast -tune zerolatency -b:v 800k -g 25 -pix_fmt yuv420p \
  -c:a aac -b:a 96k -f mpegts "$D/live.ts"
# HLS : 60 s en segments de 4 s
ffmpeg -loglevel error -y -i "$D/live.ts" -t 60 -c copy -f hls -hls_time 4 -hls_list_size 0 \
  -hls_playlist_type vod -hls_segment_filename "$D/hls/seg%03d.ts" "$D/hls/index.m3u8"
# Film : 2 min MP4 lisible pendant le téléchargement
ffmpeg -loglevel error -y -f lavfi -i "smptehdbars=size=1280x720:rate=25" -f lavfi -i "sine=frequency=660" \
  -t 120 -c:v libx264 -preset ultrafast -b:v 1500k -g 50 -pix_fmt yuv420p -c:a aac -b:a 128k \
  -movflags +faststart "$D/movie.mp4"
# Épisodes de séries : MKV avec son Dolby AC3 (format que beaucoup de box ne décodent pas seules)
# (6 min : assez long pour le panneau "Épisode suivant" qui apparaît à la fin)
ffmpeg -loglevel error -y -stream_loop 2 -i "$D/movie.mp4" -t 360 -c:v copy -c:a ac3 -b:a 192k "$D/episode_ac3.mkv"
# Logos de chaînes et affiches
colors=(0x185FA5 0x3B6D11 0x993556 0x0F6E56 0x854F0B)
for i in $(seq 1 20); do
  c=${colors[$((i % 5))]}
  ffmpeg -loglevel error -y -f lavfi -i "color=c=$c:s=200x120" -frames:v 1 "$D/img/$i.png"
done
for i in 0 1 2 3 4; do
  ffmpeg -loglevel error -y -f lavfi -i "color=c=${colors[$i]}:s=300x450" -frames:v 1 "$D/img/p$i.png"
done
ls -la "$D" "$D/hls" | head -30
