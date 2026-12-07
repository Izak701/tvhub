// ColorMusic ESP32 — цветомузыка: AUX + микрофон MAX9814, кнопка, Wi-Fi, Алиса (MQTT, wqtt.ru), «Спектр» с телефона
// Библиотеки: FastLED, arduinoFFT 2.x, PubSubClient. Плата: ESP32 Dev Module.
#include <WiFi.h>
#include <WebServer.h>
#include <WiFiUdp.h>
#include <ESPmDNS.h>
#include <PubSubClient.h>
#include <Preferences.h>
#include <FastLED.h>
#include <arduinoFFT.h>

// ===== НАСТРОЙКИ =====
const char *SSID = "wifi", *PASS = "password";
const char *MQ_HOST = "";               // из dash.wqtt.ru, пусто = без Алисы
const int   MQ_PORT = 1883;
const char *MQ_USER = "", *MQ_PASS = "";
#define TOPIC    "cm"                   // команды: cm/power cm/bright cm/mode cm/src
#define NUM_LEDS 60
#define LED_PIN  13
#define BTN_PIN  4
#define PIN_L    36                   // AUX левый (VP)
#define PIN_R    39                   // AUX правый (VN)
#define PIN_MIC  34                   // микрофон MAX9814
#define PL (S.mic ? PIN_MIC : PIN_L)
#define PR (S.mic ? PIN_MIC : PIN_R)
#define MAX_MA   2500                   // предел тока ленты, мА
#define PHONE_PORT 47810                // UDP от приложения «Спектр»
#define PHONE_AUTO 1                    // 1 — пока «Спектр» шлёт, лента сама на него переключается
#define AMBI_PORT 47811                 // UDP от Kino: подсветка за телевизором (Ambilight)
#define AMBI_AUTO 1                     // 1 — пока Kino шлёт цвета, лента сама переключается на подсветку
#define AMBI_START 0                    // светодиод в левом нижнем углу ТВ (лента идёт по часовой стрелке)
#define AMBI_REV 0                      // 1 — если лента наклеена против часовой
#define MODES    11

const char *NAMES[] = {"VU", "VU радуга", "5 полос", "3 полосы", "1 полоса", "Строб", "Радуга", "Бегущие", "Спектр", "От телефона", "Подсветка ТВ"};
const char *WORDS[] = {"one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven"};  // режимы Алисы
const uint8_t HUES[] = {HUE_RED, HUE_GREEN, HUE_YELLOW}, BANDS[] = {1, 4, 26, 64};  // бины: бас/середина/верх

CRGB leds[NUM_LEDS];
float re[128], im[128];
ArduinoFFT<float> fft(re, im, 128, 10000);
WebServer web(80);
WiFiUDP udp, udpA;
WiFiClient net;
PubSubClient mq(net);
Preferences nvs;

struct Cfg { uint8_t mode = 0, bright = 150; bool on = true, mic = true; float nVu = 40, nSp = 20; } S;  // mic: источник звука
int biasL = 2048, biasR = 2048;
float lvl[2], aver = 50, bAver[3] = {1, 1, 1};
uint8_t bBr[3];
bool flash[3];

// ===== ЗВУК =====
void bias() {
  long l = 0, r = 0;
  for (int i = 0; i < 2000; i++) l += analogRead(PL), r += analogRead(PR);
  biasL = l / 2000, biasR = r / 2000;
}
void vuRead(float &l, float &r) {
  int a = 0, b = 0;
  for (int i = 0; i < 100; i++) a = max(a, abs(analogRead(PL) - biasL)), b = max(b, abs(analogRead(PR) - biasR));
  l = a, r = b;
}
void spectrum() {
  uint32_t t = micros();
  for (int i = 0; i < 128; i++) {
    while (micros() - t < 100) {}
    t += 100;
    re[i] = (analogRead(PL) - biasL + analogRead(PR) - biasR) / 2, im[i] = 0;
  }
  fft.windowing(FFTWindow::Hamming, FFTDirection::Forward);
  fft.compute(FFTDirection::Forward);
  fft.complexToMagnitude();
  for (int i = 0; i < 64; i++) re[i] = max(0.f, re[i] / 64 - S.nSp);
}
float bmax(int a, int b) { float m = 0; for (; a <= b; a++) m = max(m, re[a]); return m; }
void bands() {
  spectrum();
  for (int k = 0; k < 3; k++) {
    float v = bmax(BANDS[k], BANDS[k + 1] - 1);
    bAver[k] += (v - bAver[k]) * 0.006f;
    flash[k] = v > 0 && v > bAver[k] * 1.3f;
    bBr[k] = flash[k] ? 255 : max(30, bBr[k] - 20);
  }
}

// ===== РЕЖИМЫ =====
void vu(bool rainbow) {
  static uint8_t off;
  float v[2];
  vuRead(v[0], v[1]);
  for (int c = 0; c < 2; c++) lvl[c] += (max(0.f, v[c] - S.nVu) - lvl[c]) * 0.3f;
  aver = max(10.f, aver + ((lvl[0] + lvl[1]) / 2 - aver) * 0.006f);
  const int h = NUM_LEDS / 2;
  fill_solid(leds, NUM_LEDS, CHSV(HUE_PURPLE, 255, 30));
  for (int c = 0; c < 2; c++)
    for (int i = 0, n = min(h, int(lvl[c] * h / (aver * 1.8f))); i < n; i++)
      leds[c ? h + i : h - 1 - i] = CHSV(rainbow ? off + i * 255 / h : 96 - i * 96 / h, 255, 255);
  off += 3;
}
void stripes(int n) {  // 5 / 3 / 1 полоса
  static const uint8_t ORD[] = {0, 1, 2, 1, 0};
  bands();
  int top = bBr[1] > bBr[0] ? 1 : 0;
  if (bBr[2] > bBr[top]) top = 2;
  for (int i = 0; i < NUM_LEDS; i++) {
    int b = n == 1 ? top : n == 3 ? i * 3 / NUM_LEDS : ORD[i * 5 / NUM_LEDS];
    leds[i] = CHSV(HUES[b], 255, bBr[b]);
  }
}
void strobe() {
  static uint8_t b;
  b = millis() % 100 < 20 ? 255 : qsub8(b, 40);
  fill_solid(leds, NUM_LEDS, CHSV(0, 0, b));
}
void running() {
  bands();
  memmove(leds + 1, leds, (NUM_LEDS - 1) * sizeof(CRGB));
  int k = flash[2] ? 2 : flash[1] ? 1 : flash[0] ? 0 : -1;
  leds[0] = k < 0 ? CRGB::Black : CRGB(CHSV(HUES[k], 255, 255));
}
void spec() {
  static float mx = 20;
  static uint8_t f[NUM_LEDS];
  spectrum();
  float m = 0;
  for (int i = 0; i < NUM_LEDS; i++) {  // логарифмическая шкала частот
    int a = 2 * powf(31.5f, float(i) / NUM_LEDS), b = 2 * powf(31.5f, float(i + 1) / NUM_LEDS);
    float v = bmax(a, constrain(b, a, 63));
    m = max(m, v);
    f[i] = max(int(min(255.f, v * 255 / mx)), f[i] - 20);
    leds[i] = CHSV(i * 5, 255, f[i]);
  }
  mx = max(max(mx * 0.995f, m), 20.f);
}

// ===== ОТ ТЕЛЕФОНА («Спектр» → UDP 47810) =====
// Пакет: "CM1", N, N уровней 0…255 (низкие → высокие), бас, громкость, счётчик ударов.
uint8_t phB[32], phN, phBeat, phLastBeat, phFlash;
uint32_t phT;  // время последнего пакета
void phonePoll() {
  uint8_t b[64];
  while (udp.parsePacket() > 0) {
    int n = udp.read(b, sizeof b);
    if (n < 7 || b[0] != 'C' || b[1] != 'M' || b[2] != '1' || !b[3] || b[3] > 32 || n < 7 + b[3]) continue;
    phN = b[3];
    memcpy(phB, b + 4, phN);
    phBeat = b[6 + phN];
    phT = millis();
  }
}
bool phoneLive() { return phT && millis() - phT < 3000; }
void phone() {  // низкие в центре, высокие по краям
  static uint8_t hue;
  if (!phoneLive()) { fadeToBlackBy(leds, NUM_LEDS, 20); return; }
  if (phBeat != phLastBeat) phLastBeat = phBeat, phFlash = 255;
  hue++;
  const int h = NUM_LEDS / 2;
  for (int i = 0; i < h; i++) {
    int pos = i * (phN - 1) * 256 / max(1, h - 1), k = pos >> 8, fr = pos & 255, k2 = min(k + 1, phN - 1);
    uint8_t v = (phB[k] * (255 - fr) + phB[k2] * fr) >> 8;
    v = scale8(v, v) | (v >> 2);  // тихое темнее
    CRGB c = CHSV(i * 200 / h + (hue >> 3), 240, v);
    c += CRGB(phFlash / 4, phFlash / 4, phFlash / 4);
    leds[h - 1 - i] = blend(leds[h - 1 - i], c, 160);
    leds[h + i] = leds[h - 1 - i];
  }
  if (NUM_LEDS & 1) leds[NUM_LEDS - 1] = leds[NUM_LEDS - 2];
  phFlash = qsub8(phFlash, 40);
}

// ===== УПРАВЛЕНИЕ =====
void publish() {
  if (!mq.connected()) return;
  mq.publish(TOPIC "/power/state", S.on ? "1" : "0", true);
  mq.publish(TOPIC "/bright/state", String(S.bright * 100 / 255).c_str(), true);
  mq.publish(TOPIC "/mode/state", WORDS[S.mode], true);
  mq.publish(TOPIC "/src/state", S.mic ? "1" : "0", true);
}
void calibrate() {  // в тишине: запоминает уровень шума
  FastLED.clear(true);
  delay(300);
  bias();
  S.nSp = 0;
  float a = 0, b = 0, l, r;
  for (int i = 0; i < 30; i++) vuRead(l, r), a = max(a, max(l, r)), spectrum(), b = max(b, bmax(1, 63));
  S.nVu = a * 1.3f + 10, S.nSp = b * 1.3f + 5;
}
int toInt(const String &s) {
  if (s == "true" || s == "on") return 1;
  for (int i = 0; i < MODES; i++) if (s == WORDS[i]) return i + 1;
  return s.toInt();
}
void cmd(const String &k, const String &val) {
  int v = toInt(val);
  if (k == "power") S.on = v;
  else if (k == "bright") S.bright = constrain(v, 1, 100) * 255 / 100;
  else if (k == "mode") S.mode = constrain(v, 1, MODES) - 1, S.on = true;
  else if (k == "cal") calibrate();
  else if (k == "src") S.mic = v, bias();  // 1 — микрофон, 0 — AUX
  else return;
  FastLED.setBrightness(S.bright);
  if (!S.on) FastLED.clear(true);
  nvs.putBytes("s", &S, sizeof S);
  publish();
}
void button() {
  static bool was;
  static uint32_t t;
  bool down = !digitalRead(BTN_PIN);
  if (down && !was) t = millis();
  if (!down && was) {
    uint32_t h = millis() - t;
    if (h > 3000) cmd("cal", "");                          // > 3 с — калибровка шума
    else if (h > 800) cmd("power", S.on ? "0" : "1");      // 1–3 с — вкл/выкл
    else if (h > 40) cmd("mode", String(S.mode % MODES + 2));  // клик — следующий режим
  }
  was = down;
}

const char PAGE[] PROGMEM = R"(<!DOCTYPE html><meta charset=utf-8><meta name=viewport content="width=device-width">
<style>body{font:16px sans-serif;margin:12px}button{width:31%;height:3em;margin:1%}input{width:96%}</style>
<h3>ColorMusic</h3><button onclick=c('power',1)>Вкл</button><button onclick=c('power',0)>Выкл</button><button onclick=c('cal',0)>Калибровка</button><br><button onclick=c('src',1)>Микрофон</button><button onclick=c('src',0)>AUX</button>
<p>Яркость<input type=range min=1 max=100 onchange=c('bright',this.value)><p id=m>
<script>function c(k,v){fetch(`/c?k=${k}&v=${v}`)}
'VU,VU радуга,5 полос,3 полосы,1 полоса,Строб,Радуга,Бегущие,Спектр,От телефона,Подсветка ТВ'.split(',').forEach((n,i)=>m.innerHTML+=`<button onclick=c('mode',${i+1})>${n}</button>`)</script>)";

void mqttTick() {
  static uint32_t t;
  if (*MQ_HOST && WiFi.isConnected() && !mq.connected() && millis() - t > 5000) {
    t = millis();
    if (mq.connect("colormusic", MQ_USER, MQ_PASS)) mq.subscribe(TOPIC "/+"), publish();
  }
  mq.loop();
}

void setup() {
  Serial.begin(115200);
  pinMode(BTN_PIN, INPUT_PULLUP);
  FastLED.addLeds<WS2812B, LED_PIN, GRB>(leds, NUM_LEDS);
  FastLED.setMaxPowerInVoltsAndMilliamps(5, MAX_MA);
  nvs.begin("cm");
  nvs.getBytes("s", &S, sizeof S);
  FastLED.setBrightness(S.bright);
  bias();
  WiFi.begin(SSID, PASS);
  web.on("/", [] { web.send_P(200, "text/html", PAGE); });
  web.on("/c", [] { cmd(web.arg("k"), web.arg("v")); web.send(200); });
  web.begin();
  udp.begin(PHONE_PORT);
  udpA.begin(AMBI_PORT);
  mq.setServer(MQ_HOST, MQ_PORT);
  mq.setCallback([](char *t, byte *p, unsigned n) { cmd(String(t + strlen(TOPIC) + 1), String((char *)p, n)); });
}

// ===== ПОДСВЕТКА ЗА ТВ (Kino → UDP 47811) =====
// Пакет: "AM1", N, N×(R,G,B) — зоны по часовой стрелке от левого нижнего угла экрана.
CRGB amZ[64];
uint8_t amN;
uint32_t amT;
void ambiPoll() {
  uint8_t b[4 + 64 * 3];
  while (udpA.parsePacket() > 0) {
    int n = udpA.read(b, sizeof b);
    if (n < 4 || b[0] != 'A' || b[1] != 'M' || b[2] != '1' || b[3] > 64 || n < 4 + b[3] * 3) continue;
    amN = b[3];
    for (int i = 0; i < amN; i++) amZ[i] = CRGB(b[4 + i * 3], b[5 + i * 3], b[6 + i * 3]);
    amT = millis();
  }
}
bool ambiLive() { return amT && amN && millis() - amT < 3000; }
void ambi() {
  if (!ambiLive()) { fadeToBlackBy(leds, NUM_LEDS, 20); return; }
  for (int i = 0; i < NUM_LEDS; i++) {
    int pos = i * amN * 256 / NUM_LEDS, k = pos >> 8, fr = pos & 255, k2 = (k + 1) % amN;  // плавно между зонами
    CRGB c = blend(amZ[k], amZ[k2], fr);
    int j = (AMBI_REV ? NUM_LEDS - 1 - i : i) + AMBI_START;
    j %= NUM_LEDS;
    leds[j] = blend(leds[j], c, 90);  // мягкая смена, без мерцания
  }
}

void loop() {
  web.handleClient();
  mqttTick();
  button();
  static bool shown;
  if (WiFi.isConnected() && !shown) shown = true, MDNS.begin("colormusic"), Serial.println(WiFi.localIP());  // http://colormusic.local
  phonePoll();
  ambiPoll();
  if (!S.on) return delay(20);
  if (S.mode == 10 || (AMBI_AUTO && ambiLive())) { ambi(); FastLED.show(); return delay(5); }
  if (S.mode == 9 || (PHONE_AUTO && phoneLive())) { phone(); FastLED.show(); return delay(5); }
  switch (S.mode) {
    case 0: case 1: vu(S.mode); break;
    case 2: stripes(5); break;
    case 3: stripes(3); break;
    case 4: stripes(1); break;
    case 5: strobe(); break;
    case 6: fill_rainbow(leds, NUM_LEDS, millis() / 30, 4); break;
    case 7: running(); break;
    case 8: spec(); break;
  }
  FastLED.show();
}
