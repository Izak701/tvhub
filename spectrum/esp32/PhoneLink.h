// PhoneLink.h — режим «От телефона» для ColorMusic ESP32.
// Лента повторяет приложение «Спектр»: оно слушает звук и шлёт полосы по Wi‑Fi (UDP 47810).
// Свой микрофон в этом режиме не нужен.
//
// Подключение (3 правки в ColorMusic_ESP32.ino):
//   1) После строки с  CRGB leds[NUM_LEDS];  добавить:   #include "PhoneLink.h"
//   2) В конце setup() (после подключения к Wi‑Fi):      phoneBegin();
//   3) В начале loop(), сразу после  if (!S.on) {...}:
//          if (S.mode == 9 || phoneActive()) { phoneMode(); FastLED.show(); return; }
//      и в кнопке/веб-странице поменять  % 9  на  % 10  (режим 9 = «От телефона»).
//
// Если пакеты идут, лента сама переходит на телефон (phoneActive) и возвращается
// к своим режимам через 3 с после того, как «Спектр» перестал слать.
// Пакет: "CM1", N, N уровней 0…255, бас, громкость, счётчик ударов.

#pragma once
#include <WiFiUdp.h>

#define PHONE_PORT  47810
#define PHONE_AUTO  1        // 1 — переключаться на телефон автоматически, 0 — только режим 9

static WiFiUDP phoneUdp;
static uint8_t phoneBands[32];
static uint8_t phoneN = 0, phoneBass = 0, phoneVol = 0, phoneBeat = 0, phoneLastBeat = 0;
static uint32_t phoneLastPkt = 0;
static uint8_t phoneFlash = 0;
static uint8_t phoneHue = 0;

void phoneBegin() {
  phoneUdp.begin(PHONE_PORT);
}

// Принять все пришедшие пакеты, оставить последний.
static void phonePoll() {
  int len;
  uint8_t buf[64];
  while ((len = phoneUdp.parsePacket()) > 0) {
    int n = phoneUdp.read(buf, sizeof(buf));
    if (n < 7 || buf[0] != 'C' || buf[1] != 'M' || buf[2] != '1') continue;
    uint8_t cnt = buf[3];
    if (cnt == 0 || cnt > 32 || n < 4 + cnt + 3) continue;
    phoneN = cnt;
    memcpy(phoneBands, buf + 4, cnt);
    phoneBass = buf[4 + cnt];
    phoneVol  = buf[5 + cnt];
    phoneBeat = buf[6 + cnt];
    phoneLastPkt = millis();
  }
}

bool phoneActive() {
  phonePoll();
  return PHONE_AUTO && phoneLastPkt && millis() - phoneLastPkt < 3000;
}

// Спектр от центра к краям: низкие в середине, высокие по краям, цвет по частоте.
void phoneMode() {
  phonePoll();
  if (!phoneN || millis() - phoneLastPkt > 3000) {   // нет связи — плавно гаснем
    fadeToBlackBy(leds, NUM_LEDS, 20);
    return;
  }
  if (phoneBeat != phoneLastBeat) { phoneLastBeat = phoneBeat; phoneFlash = 255; }
  phoneHue++;

  const int half = NUM_LEDS / 2;
  for (int i = 0; i < half; i++) {
    // какая полоса приходится на этот светодиод (с интерполяцией)
    uint16_t pos = (uint32_t)i * (phoneN - 1) * 256 / max(1, half - 1);
    uint8_t b0 = pos >> 8, fr = pos & 0xFF;
    uint8_t b1 = min<uint8_t>(b0 + 1, phoneN - 1);
    uint8_t v = ((uint16_t)phoneBands[b0] * (255 - fr) + (uint16_t)phoneBands[b1] * fr) >> 8;
    v = scale8(v, v) | (v >> 2);                       // контраст: тихое темнее
    CRGB c = CHSV(map(i, 0, half, 0, 200) + (phoneHue >> 3), 240, v);
    if (phoneFlash) c += CRGB(scale8(phoneFlash, 60), scale8(phoneFlash, 60), scale8(phoneFlash, 60));
    // плавность: не падаем резко
    leds[half - 1 - i] = blend(leds[half - 1 - i], c, 160);
    leds[half + i]     = leds[half - 1 - i];
  }
  if (NUM_LEDS & 1) leds[NUM_LEDS - 1] = leds[NUM_LEDS - 2];
  phoneFlash = qsub8(phoneFlash, 40);
}
