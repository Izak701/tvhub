cd /tmp/ds
C(){ [ -d $2/.git ] || GIT_LFS_SKIP_SMUDGE=1 timeout 400 git clone -q --depth 1 --filter=blob:none --no-checkout https://github.com/$1 $2 2>&1 | grep -v "^Auto\|^See" | tail -1; }
D(){ C $1 $2; for k in 1 2 3; do rm -f $2/.git/index.lock; timeout 900 python3 -I /tmp/tr/get.py $2 $3 $4 && break; done; }
(D microsoft/MS-SNSD snsd 3500 clean_train; D microsoft/MS-SNSD snsd 128 noise; echo SPEECH) &
(D karolpiczak/ESC-50 esc 2000; D UltraStar-Deluxe/songs us 80; D TEN-framework/ten-vad tenvad 60; D jtkim-kaist/VAD kvad 60; D wesnoth/wesnoth wesnoth 60 data/core/music; D SuperTux/supertux supertux 80 data/music; D Anuken/Mindustry mind 20 assets/music) &
(D 00-Evan/shattered-pixel-dungeon spd 40 core/src/main/assets/music; D unknown-horizons/unknown-horizons uh 20 audio/music; D freegish/freegish gish 10 music; D hedgewars/hw hw 700 share/hedgewars/Data/Sounds/voices; D widelands/widelands wl 70 music; D ValyriaTear/ValyriaTear vt 70 mus; D FreeCol/freecol fc 70 music; D flareteam/flare-game flare 70 music; D pioneerspacesim/pioneer pio 70 music; D MegaGlest/megaglest-data mg 70 music; D solarus-games/zsdx sol 70 music) &
wait; echo DL_DONE; du -sh /tmp/ds/*/
