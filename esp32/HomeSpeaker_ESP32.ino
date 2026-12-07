// HomeSpeaker ESP32 — колонка для «Домашнего кинотеатра» Kino.
// ESP32 + I2S-усилитель MAX98357A (или любой I2S ЦАП) + динамик 4–8 Ом.
// Звук приходит по Wi‑Fi от Kino на ТВ и играет точно в назначенный момент (часы сверяются с ТВ).
//
// Подключение MAX98357A:  BCLK → GPIO26,  LRC → GPIO25,  DIN → GPIO22,  VIN → 5V,  GND → GND.
// Плата: любая ESP32 (не S2/C3), ядро Arduino ESP32 2.x или 3.x.

#include <WiFi.h>
#include <WiFiUdp.h>
#include <driver/i2s.h>
#include <esp_timer.h>

// ===== НАСТРОЙКИ =====
const char *WIFI_SSID = "MyWiFi";
const char *WIFI_PASS = "password";
const char *NAME = "Колонка ESP32";   // так она будет видна в Kino
#define PIN_BCLK 26
#define PIN_LRC  25
#define PIN_DIN  22
#define VOLUME   0.8f                  // 0…1, общая громкость (тонко — в Kino)

// ===== ПРОТОКОЛ (как в Kino, ht/Ht.kt) =====
#define SRC_PORT 47830
#define SPK_PORT 47831
#define FS 48000
#define FRAME 480
#define SLOTS 48                       // очередь ~0,5 с
#define DMA_CNT 6
#define DMA_LEN 240
#define DMA_LAT ((int64_t)DMA_CNT * DMA_LEN * 1000000 / FS)

WiFiUDP udp;
IPAddress src;
bool haveSrc = false;
char myId[13];

// ----- часы: время источника − наше -----
struct Sample { int64_t rtt, off; };
Sample samples[16];
int nSamples = 0, sIdx = 0;
volatile int64_t offset = 0;
volatile bool synced = false;
int64_t now() { return esp_timer_get_time(); }

void onPong(uint8_t *b, int len) {
  if (len < 20) return;
  int64_t t1, t2; memcpy(&t1, b + 4, 8); memcpy(&t2, b + 12, 8);
  int64_t t3 = now(), rtt = t3 - t1;
  if (rtt < 0 || rtt > 500000) return;
  samples[sIdx] = {rtt, t2 - (t1 + t3) / 2};
  sIdx = (sIdx + 1) % 16; if (nSamples < 16) nSamples++;
  int best = 0;
  for (int i = 1; i < nSamples; i++) if (samples[i].rtt < samples[best].rtt) best = i;
  offset = samples[best].off;
  synced = true;
}

// ----- очередь звука -----
struct Slot { volatile bool used; int64_t at; int16_t pcm[FRAME]; uint16_t n; };
Slot q[SLOTS];
portMUX_TYPE qMux = portMUX_INITIALIZER_UNLOCKED;

void push(int64_t at, uint8_t *pcm, int n) {
  int freeI = -1, oldest = 0;
  for (int i = 0; i < SLOTS; i++) {
    if (!q[i].used) { freeI = i; break; }
    if (q[i].at < q[oldest].at) oldest = i;
  }
  if (freeI < 0) freeI = oldest;  // переполнение — выкидываем самый старый
  Slot &s = q[freeI];
  portENTER_CRITICAL(&qMux);
  s.used = false;
  portEXIT_CRITICAL(&qMux);
  memcpy(s.pcm, pcm, n * 2); s.n = n; s.at = at;
  portENTER_CRITICAL(&qMux);
  s.used = true;
  portEXIT_CRITICAL(&qMux);
}

int firstSlot() {
  int b = -1;
  for (int i = 0; i < SLOTS; i++) if (q[i].used && (b < 0 || q[i].at < q[b].at)) b = i;
  return b;
}

// ----- вывод -----
int16_t outBuf[(FRAME + 1) * 2];
int64_t nextTime = 0;  // когда прозвучит следующий записанный отсчёт

void writeMono(const int16_t *pcm, int n) {
  for (int i = 0; i < n; i++) { int16_t v = pcm ? (int16_t)(pcm[i] * VOLUME) : 0; outBuf[i * 2] = v; outBuf[i * 2 + 1] = v; }
  size_t w;
  i2s_write(I2S_NUM_0, outBuf, n * 4, &w, portMAX_DELAY);
  // после блокирующей записи очередь DMA почти полна → следующий отсчёт прозвучит через ~DMA_LAT
  int64_t est = now() + DMA_LAT;
  nextTime = nextTime == 0 ? est : (nextTime + (int64_t)n * 1000000 / FS) * 9 / 10 + est / 10;
}

void player(void *) {
  static int16_t zero[FRAME] = {0};
  for (;;) {
    int i = firstSlot();
    if (i < 0) { writeMono(nullptr, FRAME / 2); continue; }  // тишина
    int64_t diff = q[i].at - nextTime;
    if (diff < -20000) { q[i].used = false; continue; }                       // опоздали
    if (diff > 15000) { int k = min((int64_t)FRAME, diff * FS / 1000000); writeMono(zero, k); continue; }  // рано
    int16_t tmp[FRAME + 1]; int n = q[i].n;
    if (diff > 300) { tmp[0] = q[i].pcm[0]; memcpy(tmp + 1, q[i].pcm, n * 2); n++; }        // +1 отсчёт
    else if (diff < -300 && n > 1) { memcpy(tmp, q[i].pcm + 1, (n - 1) * 2); n--; }         // −1 отсчёт
    else memcpy(tmp, q[i].pcm, n * 2);
    q[i].used = false;
    writeMono(tmp, n);
  }
}

void sendPing() {
  if (!haveSrc) return;
  uint8_t b[12] = {'H', 'T', 'P', '?'};
  int64_t t = now(); memcpy(b + 4, &t, 8);
  udp.beginPacket(src, SRC_PORT); udp.write(b, 12); udp.endPacket();
}

void announce() {
  char js[160];
  int n = snprintf(js, sizeof js, "HTD!{\"id\":\"%s\",\"name\":\"%s\",\"kind\":\"esp32\"}", myId, NAME);
  udp.beginPacket(src, SRC_PORT); udp.write((uint8_t *)js, n); udp.endPacket();
}

void setup() {
  Serial.begin(115200);
  uint64_t mac = ESP.getEfuseMac();
  snprintf(myId, sizeof myId, "e%011llx", mac & 0xFFFFFFFFFFFULL);
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);  // без энергосбережения — иначе пакеты приходят пачками
  WiFi.begin(WIFI_SSID, WIFI_PASS);
  while (WiFi.status() != WL_CONNECTED) { delay(300); Serial.print('.'); }
  Serial.printf("\nIP: %s\n", WiFi.localIP().toString().c_str());
  udp.begin(SPK_PORT);

  i2s_config_t cfg = {};
  cfg.mode = (i2s_mode_t)(I2S_MODE_MASTER | I2S_MODE_TX);
  cfg.sample_rate = FS;
  cfg.bits_per_sample = I2S_BITS_PER_SAMPLE_16BIT;
  cfg.channel_format = I2S_CHANNEL_FMT_RIGHT_LEFT;
  cfg.communication_format = I2S_COMM_FORMAT_STAND_I2S;
  cfg.dma_buf_count = DMA_CNT;
  cfg.dma_buf_len = DMA_LEN;
  cfg.tx_desc_auto_clear = true;
  i2s_pin_config_t pins = {};
  pins.mck_io_num = I2S_PIN_NO_CHANGE;
  pins.bck_io_num = PIN_BCLK; pins.ws_io_num = PIN_LRC; pins.data_out_num = PIN_DIN; pins.data_in_num = I2S_PIN_NO_CHANGE;
  i2s_driver_install(I2S_NUM_0, &cfg, 0, nullptr);
  i2s_set_pin(I2S_NUM_0, &pins);
  xTaskCreatePinnedToCore(player, "play", 8192, nullptr, 5, nullptr, 1);
}

uint8_t rx[1500];
uint32_t lastPing = 0, pings = 0;

void loop() {
  int len;
  while ((len = udp.parsePacket()) > 0) {
    int n = udp.read(rx, sizeof rx);
    if (n < 4) continue;
    if (!memcmp(rx, "HTD?", 4)) {
      if (!haveSrc || src != udp.remoteIP()) { src = udp.remoteIP(); haveSrc = true; nSamples = 0; synced = false; pings = 0; }
      announce();
    } else if (!memcmp(rx, "HTP!", 4)) {
      onPong(rx, n);
    } else if (!memcmp(rx, "HTA1", 4) && n >= 18 && synced) {
      int64_t at; uint16_t cnt; memcpy(&at, rx + 8, 8); memcpy(&cnt, rx + 16, 2);
      if (cnt > 0 && cnt <= FRAME && n >= 18 + cnt * 2) push(at - offset, rx + 18, cnt);
    }
  }
  if (millis() - lastPing > (pings < 20 ? 200u : 2000u)) { lastPing = millis(); pings++; sendPing(); }
  delay(1);
}
