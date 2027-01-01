# Нейросеть Kino «заставка, титры, пересказ, реклама»

Результат — `kino/app/src/main/assets/theme.bin`, считает её `SoundBrain.kt`. Здесь всё, чем она обучена (раньше программы терялись и писались заново).

```
pip install torch numpy scipy soundfile        # и ffmpeg
mkdir -p /tmp/ds /tmp/tr; cp get.py /tmp/tr; cd /tmp/tr && bash <здесь>/dl.sh   # открытые записи с GitHub, ~40 мин
python beats.py; python prep.py                # → /tmp/tr/src.pkl
python train.py 5000 /tmp/tr/n.pt ../../kino/app/src/main/assets/theme.bin 1.5e-3    # ~75 мин на 2 ядрах
python export.py /tmp/tr/n.pt /tmp/tr/n.bin
python exam.py 606 /tmp/tr/ex 100; python check.py /tmp/tr/ex ../../kino/app/src/main/assets/theme.bin /tmp/tr/n.bin
```

Серии собраны из записей, настоящих сериалов в обучении нет. Экзамен — из записей, которых сеть не слышала.
С новой сетью уроки на устройствах начинаются заново (к ней привязаны `sound-school*.bin`).
