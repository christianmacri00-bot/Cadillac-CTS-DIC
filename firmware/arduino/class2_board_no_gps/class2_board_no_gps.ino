// Class 2 board firmware for the Arduino Nano R4, no-GPS build: the OnStar module's GPS frames never leave the board.
// Open in the Arduino IDE, pick the Arduino Nano R4 board, and upload.
// A copy of firmware/src/main.cpp: change that file, then copy it here.

#define NO_GPS

// Class 2 (SAE J1850 VPW, 10.4 kbps) receiver and transmitter for the Arduino Nano R4 on the Class 2
// interface board (hardware/). It reports every bus frame to the head-unit app over USB and
// sends the frames the app asks for.
//
// Timing comes from the Cortex-M4 cycle counter (48 ticks per us).
//   - Receive: D8's pin-change interrupt, raised above USB, timestamps each edge for the decoder.
//   - Transmit: a tight loop with interrupts off drives D10 and watches D8, timing each symbol from
//     the bus edge that starts it and checking arbitration as it goes. Its edges go through the
//     decoder too, so our own frame comes back as an echo to check. A frame takes ~15 ms at most.
//
// D8 comes from an inverting stage: bus active (~7 V) -> LOW, passive (0 V) -> HIGH. D10 HIGH drives
// the bus active; it is LOW except while sending.
//
// Output, once a host opens the port (DTR): one line per frame,
//   <ms>  <bytes in hex>  ok | CRC | ERR <reason>  [IFR <bytes>]
// (GM header first, CRC last), plus report lines starting "#".
// Commands: TX ON | TX OFF | TX <hex bytes, no CRC>. Each frame sent is reported ("# TX ...") and
// checked against its echo off the bus ("# TX echo ok").
// Wideband AFR (Zt-3 linear output on A0, its ground sensed on A1), ten times a second:
//   @AFR <AFR x 100> <millivolts>      e.g. "@AFR 1470 2237"
// The app ignores it unless it knows the line; it carries no "ok", so it is never taken for a frame.
//
// Two builds, otherwise identical: the no-GPS one (recommended: the app doesn't use the position), which
// never reports the OnStar module's GPS frames, so the car's position never leaves the board; and the
// with-GPS one, which passes them through. PlatformIO: env nano_r4_no_gps (the default) or
// nano_r4_with_gps. Arduino IDE: the sketches in arduino/, copies of this file (keep them in step).

#include <Arduino.h>
#include <FspLinkIrq.h>  // getIrqIndexFromPin: D8's interrupt, raised above USB in setup()
#include <WDT.h>         // watchdog: resets the board if loop() hangs, letting go of D10

// Set by the core when an upload (Arduino IDE or PlatformIO) asks for the bootloader. The core gets
// there by letting the watchdog run out, so loop() stops feeding it; otherwise the upload fails with
// "Lost device after RESET?".
extern bool is_watchdog_reset_in_progress_for_upload;

// ---------- timing ----------

// The cycle counter wraps every ~89 s; every comparison below is a difference of two readings,
// which stays correct across a wrap.
const uint32_t TICKS_PER_US = 48;

static inline uint32_t ticks() { return DWT->CYCCNT; }  // the cycle counter, free running

// J1850 VPW receive windows, in microseconds.
const uint32_t MIN_US = 34;    // anything shorter is noise
const uint32_t SHORT_US = 96;  // 34-96: short symbol (nominal 64)
const uint32_t LONG_US = 163;  // 96-163: long symbol (nominal 128)
const uint32_t SOF_US = 239;   // 163-239: SOF (active) or EOD (passive)
                               // over 239: EOF (passive) or break (active)

const uint32_t MIN_T = MIN_US * TICKS_PER_US;
const uint32_t SHORT_T = SHORT_US * TICKS_PER_US;
const uint32_t LONG_T = LONG_US * TICKS_PER_US;
const uint32_t SOF_T = SOF_US * TICKS_PER_US;

// ---------- pins ----------

const uint8_t INPUT_PIN = 8;  // P304, IRQ9
const uint8_t TX_PIN = 10;    // P112: HIGH drives the bus active
// The same pins as port pins, for direct access: digitalRead/Write are too slow for symbol timing.
// Only ever write BUS_OUT: R_BSP_PinWrite clears a pin's interrupt select, which would silence D8.
const bsp_io_port_pin_t BUS_IN = BSP_IO_PORT_03_PIN_04;   // D8
const bsp_io_port_pin_t BUS_OUT = BSP_IO_PORT_01_PIN_12;  // D10
const uint8_t LED_PIN = LED_BUILTIN;  // flashes on each good message (pin 22 on the R4, not D13)

// Wideband AFR input (the Zt-3's analog output), on the board's AFR add-on:
//   A0: the Zt-3's white wire (linear output, 0-5 V) through 10k.
//   A1: the Zt-3's ground, sensed through 10k. No current flows on it, so it adds no ground loop;
//       A0 - A1 cancels the offset between the Zt-3's ground and this board's (the radio's) ground.
const uint8_t AFR_SIG_PIN = A0;
const uint8_t AFR_GND_PIN = A1;
const uint32_t AFR_SAMPLE_US = 500;    // one conversion every 0.5 ms, alternating pins
const uint32_t AFR_PERIOD_MS = 100;    // a report every 0.1 s, the average of ~100 conversions each
const int32_t ADC_FULL = 16383;        // 14-bit
const int32_t ADC_REF_MV = 5000;       // the board's 5 V is the head unit's USB: the app calibrates
const int32_t AFR_AT_0V_X100 = 960;    // the Zt-3's output scale as set in its software: 0 V = 9.6 AFR,
const int32_t AFR_AT_5V_X100 = 2100;   //                                                5 V = 21.0 AFR

static inline bool d8High() { return R_BSP_PinRead(BUS_IN); }
static inline bool busActive() { return !d8High(); }  // D8 is inverted
static inline void drive(bool high) { R_BSP_PinWrite(BUS_OUT, high ? BSP_IO_LEVEL_HIGH : BSP_IO_LEVEL_LOW); }

// ---------- transmit settings (in ticks) ----------

const uint32_t IFS_T = 300 * TICKS_PER_US;  // idle time required before sending
const uint8_t TX_MAX = 11;                  // data bytes per frame; CRC makes 12

// Arbitration. A competing dominant bit shows up 64 us away from our own edge; the same bit
// sent by another node lands within a few us. 30 us splits the two.
const uint32_t EARLY_T = 30 * TICKS_PER_US;    // the bus went active this much before our edge: lost
const uint32_t RELEASE_T = 30 * TICKS_PER_US;  // still active this long after our release: lost
const uint32_t FOLLOW_T = 40 * TICKS_PER_US;   // still passive this long after we drive it: fault
// Input-stage delay from a bus edge to D8, for timing symbols from bus edges. Defaults: each frame
// measures its own on its SOF.
const uint32_t DELAY_ACT_T = 2 * TICKS_PER_US;
const uint32_t DELAY_PAS_T = 4 * TICKS_PER_US;
const uint32_t DELAY_MAX_T = 15 * TICKS_PER_US;  // cap on a measured delay
const uint8_t TX_RETRIES = 8;                    // tries after losing arbitration or being disturbed
const uint32_t TX_LIMIT_T = 30000UL * TICKS_PER_US;  // never hold the bus longer (a frame is ~15 ms)

const uint8_t MAX_BYTES = 16;  // a J1850 message is at most 12 bytes, plus IFR
const uint8_t QUEUE_LEN = 12;  // received frames waiting for loop()

enum : uint8_t { ERR_NONE, ERR_BITS, ERR_PULSE, ERR_BREAK, ERR_LENGTH };  // why a frame is bad
const char *const ERR_NAMES[] = {"", "bits", "pulse", "break", "length"};  // printed after "ERR"

struct Frame {
  uint32_t ms;     // millis() at end of message
  uint8_t n;       // bytes in data[]: message, then any in-frame response
  uint8_t ifrAt;   // index where the in-frame response starts (== n if none)
  uint8_t err;     // ERR_*
  uint8_t data[MAX_BYTES];
};

// Declared here, after Frame, for the Arduino IDE: it writes its own declarations of every function
// at the first one in the file (ticks(), above Frame), where Frame isn't known yet, and skips any
// already declared.
bool isGps(const Frame &f);
void printFrame(const Frame &f);
void checkEcho(const Frame &f);

// ---------- output ----------
// Lines are built in outBuf and written whole, or dropped: this core's USB write blocks while a host
// isn't reading, and the bus can't wait.

char outBuf[192];
size_t outLen = 0;
bool hostOpen = false;        // a host has the port open (DTR raised); refreshed each loop()
uint32_t linesDropped = 0;    // lines a connected host had no room for

void outStr(const char *s) {
  while (*s && outLen < sizeof outBuf - 2) outBuf[outLen++] = *s++;  // 2 kept for the line end
}

void outChar(char c) {
  if (outLen < sizeof outBuf - 2) outBuf[outLen++] = c;
}

void outHex(uint8_t b) {
  const char *digits = "0123456789ABCDEF";
  outChar(digits[b >> 4]);
  outChar(digits[b & 15]);
}

void outNum(uint32_t v) {
  char tmp[11];
  uint8_t n = 0;
  do {
    tmp[n++] = '0' + v % 10;
    v /= 10;
  } while (v);
  while (n) outChar(tmp[--n]);
}

// Microseconds to one decimal, from ticks.
void outUs(uint32_t t) {
  uint32_t tenths = (t * 10 + TICKS_PER_US / 2) / TICKS_PER_US;
  outNum(tenths / 10);
  outChar('.');
  outChar('0' + tenths % 10);
}

// Ends the line and writes it, if a host is listening and has room.
void outEnd() {
  outBuf[outLen++] = '\r';
  outBuf[outLen++] = '\n';
  if (hostOpen) {
    if ((size_t)Serial.availableForWrite() >= outLen) Serial.write((const uint8_t *)outBuf, outLen);
    else linesDropped++;
  }
  outLen = 0;
}

void outLine(const char *s) {
  outStr(s);
  outEnd();
}

// ---------- decoder ----------

// Shared by the D8 interrupt and the transmit loop, never at once (the loop runs with interrupts off).
enum : uint8_t { IDLE, MESSAGE, IFR_START, IFR };
volatile uint8_t state = IDLE;
volatile uint32_t lastEdge;   // ticks at the last edge
volatile bool lastD8 = true;  // D8's level after the last edge handled
uint8_t curByte, nBits;       // the byte coming in, and its bits so far
Frame cur;                    // the frame coming in

// Finished messages, handed from the interrupt to loop().
Frame queue[QUEUE_LEN];
volatile uint8_t head = 0, tail = 0;
volatile uint16_t dropped = 0;  // lost to a full queue

// J1850 CRC: polynomial 0x1D, initial 0xFF, result inverted.
uint8_t crc8(const uint8_t *p, uint8_t len) {
  uint8_t crc = 0xFF;
  while (len--) {
    crc ^= *p++;
    for (uint8_t i = 0; i < 8; i++) crc = (crc & 0x80) ? (crc << 1) ^ 0x1D : crc << 1;
  }
  return ~crc;
}

// Ends the frame coming in (keeping its first error) and queues it for loop().
void finish(uint8_t err) {
  if (err == ERR_NONE && nBits != 0) err = ERR_BITS;  // ended mid-byte
  if (cur.err == ERR_NONE) cur.err = err;
  if (cur.ifrAt > cur.n) cur.ifrAt = cur.n;
  cur.ms = millis();
  uint8_t next = (head + 1) % QUEUE_LEN;
  if (next == tail) dropped++;
  else {
    queue[head] = cur;
    head = next;
  }
  state = IDLE;
}

// EOD: the message is complete; an in-frame response may follow.
void endOfData() {
  if (nBits != 0) cur.err = ERR_BITS;
  if (state == MESSAGE) cur.ifrAt = cur.n;
  nBits = 0;
  state = IFR_START;
}

// Handle one pulse that just ended. active = bus was high during it.
void pulse(bool active, uint32_t width) {
  if (state == IDLE) {
    if (active && width >= LONG_T && width < SOF_T) {  // SOF
      cur.n = 0;
      cur.ifrAt = 0xFF;
      cur.err = ERR_NONE;
      curByte = 0;
      nBits = 0;
      state = MESSAGE;
    }
    return;
  }
  if (width < MIN_T) return finish(ERR_PULSE);
  if (width >= SOF_T) return finish(active ? ERR_BREAK : ERR_NONE);  // break or EOF
  if (width >= LONG_T) {
    if (!active) return endOfData();
    return finish(ERR_PULSE);
  }
  if (state == IFR_START) {
    // Normalization bit (active) before the in-frame response.
    if (!active) return finish(ERR_PULSE);
    state = IFR;
    return;
  }
  // Data bit: short passive or long active = 0 (0 is the dominant bit);
  // long passive or short active = 1.
  bool isLong = width >= SHORT_T;
  curByte = (curByte << 1) | (active != isLong);
  if (++nBits == 8) {
    if (cur.n >= MAX_BYTES) return finish(ERR_LENGTH);
    cur.data[cur.n++] = curByte;
    nBits = 0;
  }
}

// ---------- transmit ----------

// txDur holds each symbol's width in ticks: SOF, then one per bit. Symbol k is active when k is even
// (SOF, then bits alternate starting passive); k == txCount is EOD.
uint8_t txBuf[TX_MAX + 1];  // the frame to send, CRC included
uint8_t txLen;
uint32_t txDur[1 + 8 * (TX_MAX + 1)];
uint8_t txCount;
enum : uint8_t { CHECK_NONE, CHECK_ACTIVE, CHECK_RELEASE };  // what the next timeout looks for
// TX_DISTURBED: the bus did something mid-frame our frame can't explain (another node starting
// inside it, e.g. a module waking up); retried like a lost arbitration.
enum : uint8_t { TX_DONE, TX_LOST, TX_DISTURBED, TX_FAULT, TX_NO_FOLLOW, TX_RUNNING };
volatile uint8_t txResult = TX_DONE;
volatile uint32_t txDelayAct, txDelayPas;  // input-stage delays measured on this frame's SOF
volatile bool txResultReady = false;  // a frame finished sending; loop() hasn't handled it yet

// Sends the frame in txDur; our SOF starts 10 us from now. Call with interrupts off. Each symbol is
// timed from the bus edge that starts it, so a node starting the same bit slightly earlier is
// followed. If another node's dominant 0 beats our 1 (it goes active while we're passive, or holds
// the bus after we let go), we stop driving at once and its frame carries on undamaged.
uint8_t txLoop() {
  const uint32_t started = ticks();
  uint8_t k = 0;               // the symbol the next bus edge starts
  bool level = false;          // what we are driving on D10
  bool toggleDue = false;      // `level` flips at toggleAt
  uint32_t toggleAt = 0;
  uint32_t changedAt = started;  // when D10 last changed
  uint8_t check = CHECK_NONE;
  uint32_t checkAt = 0;
  uint8_t result = TX_RUNNING;
  bool lastBus = busActive();

  txDelayAct = DELAY_ACT_T;
  txDelayPas = DELAY_PAS_T;

  // One bus edge while sending. Returns a result to stop, else TX_RUNNING.
  auto onEdge = [&](bool active, uint32_t now) -> uint8_t {
    if (active != (k % 2 == 0)) return TX_DISTURBED;  // out of step with the bus
    bool ours = level == active;
    if (!ours) {
      if (!active) return TX_DISTURBED;  // passive while we drive it (a missed edge)
      // Another node went active first. Far ahead of our edge: its 0 beat our 1.
      if ((int32_t)(toggleAt - now) > (int32_t)EARLY_T) return TX_LOST;
    }
    // Measure the input stage's delays on our own SOF edges.
    if (k == 0 && ours) txDelayAct = min(now - changedAt, DELAY_MAX_T);
    if (k == 1) txDelayPas = min(now - changedAt, DELAY_MAX_T);
    if (k == txCount) return TX_DONE;  // the bus went passive after our last bit: EOD

    uint32_t edge = now - (active ? txDelayAct : txDelayPas);  // when the bus really changed
    uint32_t end = edge + txDur[k];
    if ((int32_t)(end - ticks()) < (int32_t)(4 * TICKS_PER_US)) return TX_DISTURBED;  // can't schedule in time
    if (active && !level) {  // same bit, a little early: join it now
      level = true;
      drive(true);
      changedAt = now;
    }
    toggleAt = end;
    toggleDue = true;
    k++;
    // The change at `end` releases the bus (if it stays active, another node is sending a 0) or
    // drives it (if it stays passive, our transmit or receive stage isn't working).
    check = active ? CHECK_RELEASE : CHECK_ACTIVE;
    checkAt = end + (active ? RELEASE_T : FOLLOW_T);
    return TX_RUNNING;
  };

  toggleAt = started + 10 * TICKS_PER_US;  // SOF starts in 10 us
  toggleDue = true;
  check = CHECK_ACTIVE;
  checkAt = toggleAt + FOLLOW_T;

  while (result == TX_RUNNING) {
    uint32_t now = ticks();
    if (toggleDue && (int32_t)(now - toggleAt) >= 0) {  // our next symbol starts
      level = !level;
      drive(level);
      changedAt = now;
      toggleDue = false;
    }
    bool active = busActive();
    if (active != lastBus) {
      // A bus edge: decode it exactly as the D8 interrupt would, then time our next symbol from it.
      uint32_t width = now - lastEdge;
      lastEdge = now;
      lastD8 = !active;
      pulse(lastBus, width);
      lastBus = active;
      result = onEdge(active, now);
      continue;
    }
    if (check != CHECK_NONE && (int32_t)(now - checkAt) >= 0) {
      // We released the bus but it stayed active: another node's 0 beat our 1. Or we drove it
      // and D8 never saw it go active: let go at once.
      result = check == CHECK_RELEASE ? TX_LOST : TX_NO_FOLLOW;
      break;
    }
    if (now - started > TX_LIMIT_T) result = TX_FAULT;  // never hold the bus
  }

  drive(false);
  lastD8 = d8High();  // so the interrupt left pending by edges seen here is ignored
  return result;
}

// D8 changed. Timestamp first, then decode.
void onBusEdge() {
  uint32_t now = ticks();
  bool d8 = d8High();
  if (d8 == lastD8) return;  // no change: an edge the transmit loop already handled, or a glitch
  lastD8 = d8;
  uint32_t width = now - lastEdge;
  lastEdge = now;
  // D8 rising means the bus just went passive, so the pulse that ended was active.
  pulse(d8, width);
}

// Turns txBuf into symbol widths (txDur).
void buildTx() {
  uint8_t n = 0;
  txDur[n++] = 200 * TICKS_PER_US;  // SOF, active
  bool active = false;              // the first data bit is passive
  for (uint8_t i = 0; i < txLen; i++) {
    for (int8_t b = 7; b >= 0; b--) {
      bool one = (txBuf[i] >> b) & 1;
      // 0 = short passive or long active; 1 = long passive or short active.
      bool isLong = active ? !one : one;
      txDur[n++] = (isLong ? 128 : 64) * TICKS_PER_US;
      active = !active;
    }
  }
  txCount = n;
}

// Sends txBuf if the bus has been idle long enough. Returns false (sending nothing) if it hasn't.
bool startTx() {
  uint32_t primask = __get_PRIMASK();
  __disable_irq();
  bool idle = state == IDLE && d8High() && (ticks() - lastEdge) > IFS_T;
  if (idle) {
    txResult = txLoop();
    txResultReady = true;
  }
  __set_PRIMASK(primask);
  return idle;
}

void stopTx() {
  drive(false);  // belt and braces: the transmit loop always ends LOW
}

// ---------- GPS ----------

#ifdef NO_GPS
const bool DROP_GPS = true;
#else
const bool DROP_GPS = false;
#endif

// The OnStar module's GPS broadcasts, xx E9 97 ...: position, speed, heading, date and time. Matched
// on the header alone, so a damaged one is caught too.
bool isGps(const Frame &f) { return f.n >= 3 && f.data[1] == 0xE9 && f.data[2] == 0x97; }

// ---------- the queue of frames to send ----------

struct TxFrame {
  uint8_t len;
  uint8_t data[TX_MAX];
};
const uint8_t TXQ_LEN = 16;
TxFrame txQ[TXQ_LEN];
uint8_t txQHead = 0, txQTail = 0;
bool txEnabled = false;  // set by TX ON

// Queues a frame (no CRC). False if TX is off, the queue is full or the length is wrong.
bool enqueue(const uint8_t *data, uint8_t len) {
  uint8_t next = (txQHead + 1) % TXQ_LEN;
  if (!txEnabled || next == txQTail || len == 0 || len > TX_MAX) return false;
  txQ[txQHead].len = len;
  memcpy(txQ[txQHead].data, data, len);
  txQHead = next;
  return true;
}

// Parses hex bytes ("68 6A F1 01 00") into buf. Returns the count, or 0 if invalid.
uint8_t parseHex(const char *p, uint8_t *buf) {
  uint8_t n = 0;
  while (*p) {
    while (*p == ' ') p++;
    if (!*p) break;
    char *end;
    unsigned long v = strtoul(p, &end, 16);
    if (end == p || v > 0xFF || n >= TX_MAX) return 0;
    buf[n++] = (uint8_t)v;
    p = end;
  }
  return n;
}

// One received frame as an output line.
void printFrame(const Frame &f) {
  outNum(f.ms);
  outChar(' ');
  for (uint8_t i = 0; i < f.ifrAt; i++) {
    outChar(' ');
    outHex(f.data[i]);
  }
  outStr("  ");
  if (f.err != ERR_NONE) {
    outStr("ERR ");
    outStr(ERR_NAMES[f.err]);
  } else if (f.ifrAt < 2 || crc8(f.data, f.ifrAt - 1) != f.data[f.ifrAt - 1]) {
    outStr("CRC");
  } else {
    outStr("ok");
  }
  if (f.ifrAt < f.n) {
    outStr("  IFR");
    for (uint8_t i = f.ifrAt; i < f.n; i++) {
      outChar(' ');
      outHex(f.data[i]);
    }
  }
  outEnd();
}

// ---------- setup ----------

// Set if the cycle counter doesn't run at 48 MHz: every symbol would be timed wrong, so transmit
// is refused.
bool clockBroken = false;

void setup() {
  // A hung loop resets the board, letting go of D10. (The 1 uF capacitor in series with D10 on the
  // board also releases a stuck-high D10.)
  WDT.begin(250);

  Serial.begin(250000);

  // Start the cycle counter, the timebase for everything.
  CoreDebug->DEMCR |= CoreDebug_DEMCR_TRCENA_Msk;
  DWT->CYCCNT = 0;
  DWT->CTRL |= DWT_CTRL_CYCCNTENA_Msk;

  pinMode(LED_PIN, OUTPUT);
  digitalWrite(TX_PIN, LOW);  // LOW before it becomes an output, so the bus is never driven
  pinMode(TX_PIN, OUTPUT);
  R_BSP_PinAccessEnable();  // lets drive() write D10's pin register directly
  drive(false);

  // Check the cycle counter against the core's microsecond timer.
  uint32_t c0 = ticks(), m0 = micros();
  delay(20);
  uint32_t perUs = (ticks() - c0) / (micros() - m0);
  if (perUs < TICKS_PER_US - 2 || perUs > TICKS_PER_US + 2) clockBroken = true;

  analogReadResolution(14);  // the RA4M1's full ADC, for the AFR input
  pinMode(AFR_SIG_PIN, INPUT);
  pinMode(AFR_GND_PIN, INPUT);

  pinMode(INPUT_PIN, INPUT);
  noInterrupts();
  lastD8 = d8High();
  lastEdge = ticks();
  interrupts();
  attachInterrupt(digitalPinToInterrupt(INPUT_PIN), onBusEdge, CHANGE);
  // Above USB (12) and the millisecond timer (14), so a busy USB can't delay an edge's timestamp.
  int irq = getIrqIndexFromPin(INPUT_PIN);
  if (irq >= 0) NVIC_SetPriority((IRQn_Type)irq, 2);
}

// Printed when a host opens the port, since anything printed earlier goes nowhere.
void announce() {
  outLine("# Class 2 board (Nano R4): ms  bytes  status  [IFR]. 'TX ON', then 'TX <hex bytes>' to transmit");
  if (clockBroken) outLine("# cycle counter is not running at 48 MHz: timing is wrong, transmit refused");
  if (!d8High()) outLine("# D8 is LOW at start: bus active, or check the input stage");
}

// ---------- loop side ----------

// The frame in txBuf, from loading until its result is handled.
bool txBusy = false;
bool pending = false;       // waiting for an idle bus to start it
uint32_t pendingMs;         // when it started waiting
uint8_t txTries;
bool awaitingEcho = false;  // sent; its echo hasn't been checked yet
uint32_t echoDeadline;

// Loads a frame into txBuf with its CRC, ready to send.
void loadTx(const uint8_t *data, uint8_t len) {
  memcpy(txBuf, data, len);
  txBuf[len] = crc8(txBuf, len);
  txLen = len + 1;
  buildTx();
  txBusy = true;
  txTries = 0;
}

// Prints `what` and the frame in txBuf.
void announceTx(const char *what) {
  outStr(what);
  for (uint8_t i = 0; i < txLen; i++) {
    outChar(' ');
    outHex(txBuf[i]);
  }
  outEnd();
}

// The frame received just after ours ended should be ours: compare it with what we sent.
void checkEcho(const Frame &f) {
  bool same = f.err == ERR_NONE && f.ifrAt == txLen;
  for (uint8_t i = 0; same && i < txLen; i++) same = f.data[i] == txBuf[i];
  if (!same) {
    outLine("# TX echo MISMATCH");
  } else {
    // Edge delays measured on the SOF (input stage), in us.
    outStr("# TX echo ok (tries ");
    outNum(txTries);
    outStr(", delays ");
    outUs(txDelayAct);
    outChar('/');
    outUs(txDelayPas);
    outStr(" us)");
    outEnd();
  }
}

// Handles a frame that just stopped sending: done, lost or disturbed (retry), or fault.
// A dead driver shows as TX_NO_FOLLOW, which is never retried.
void serviceTxResult() {
  if (!txResultReady) return;
  if (!txBusy || pending || awaitingEcho) return;
  txResultReady = false;
  if (txResult == TX_DONE) {
    awaitingEcho = true;
    echoDeadline = millis() + 20;  // the echo arrives at EOF, about 0.3 ms after EOD
  } else if ((txResult == TX_LOST || txResult == TX_DISTURBED) && txTries < TX_RETRIES) {
    outLine(txResult == TX_LOST ? "# TX lost arbitration, will retry"
                                : "# TX disturbed mid-frame (another node), will retry");
    pending = true;
    pendingMs = millis();
  } else {
    if (txResult == TX_LOST) outLine("# TX lost arbitration too often, gave up");
    else if (txResult == TX_DISTURBED) outLine("# TX disturbed too often, gave up");
    else if (txResult == TX_NO_FOLLOW)
      outLine("# TX fault: D8 didn't see the bus follow D10 (check the transmit stage, its 8 V and the receive stage); stopped");
    else outLine("# TX fault: stopped driving the bus");
    txBusy = false;
  }
}

// One command line from the host.
void handleLine(char *line) {
  uint8_t buf[TX_MAX];
  uint8_t n;
  if (strcmp(line, "TX ON") == 0) {
    if (clockBroken) {
      outLine("# cycle counter is not running at 48 MHz: transmit stays disabled");
      return;
    }
    txEnabled = true;
    outLine("# TX on");
  } else if (strcmp(line, "TX OFF") == 0) {  // also drops anything queued or in progress
    txEnabled = false;
    txQTail = txQHead;
    stopTx();
    pending = false;
    awaitingEcho = false;
    txBusy = false;
    txResultReady = false;
    outLine("# TX off");
  } else if (!txEnabled && strncmp(line, "TX", 2) == 0) {
    outLine("# TX is off: send 'TX ON' first");
  } else if (strncmp(line, "TX", 2) == 0 && (n = parseHex(line + 2, buf)) && enqueue(buf, n)) {
    // queued
  } else {
    outLine("# usage: TX ON | TX OFF | TX <1-11 hex bytes> (or queue full)");
  }
}

// Reads commands, then moves sending along: the last frame's result, its echo, the next frame.
void serviceSerial() {
  static char line[64];
  static uint8_t len = 0;

  while (Serial.available()) {
    char ch = Serial.read();
    if (ch == '\n' || ch == '\r') {
      if (len == 0) continue;
      line[len] = 0;
      len = 0;
      handleLine(line);
    } else if (len < sizeof(line) - 1) {
      line[len++] = ch;
    }
  }

  serviceTxResult();

  if (awaitingEcho && (int32_t)(millis() - echoDeadline) >= 0) {
    awaitingEcho = false;
    txBusy = false;
    outLine("# TX no echo received");
  }

  // Load the next queued frame once the previous one is finished.
  if (!txBusy && txQTail != txQHead) {
    TxFrame &q = txQ[txQTail];
    loadTx(q.data, q.len);
    txQTail = (txQTail + 1) % TXQ_LEN;
    pending = true;
    pendingMs = millis();
  }

  if (pending) {
    // startTx sends the whole frame before returning; serviceTxResult handles the result next pass.
    if (startTx()) {
      pending = false;
      txTries++;
      if (txTries == 1) announceTx("# TX");
    } else if (millis() - pendingMs > 200) {
      pending = false;
      txBusy = false;
      outLine("# TX gave up: bus never idle");
    }
  }
}

// EOF has no edge (the bus just stays passive), so loop() checks for it. Without this the last
// frame on a quiet bus would wait for the next SOF to be reported.
void serviceEof() {
  noInterrupts();
  uint32_t idle = ticks() - lastEdge;
  if (state != IDLE && lastD8 && idle > SOF_T) finish(ERR_NONE);
  // Cap the idle time at 1 s, so a cycle-counter wrap (~89 s) can't make it look short again.
  if (state == IDLE && idle > 1000000UL * TICKS_PER_US) lastEdge = ticks() - 1000000UL * TICKS_PER_US;
  interrupts();
}

// The AFR input: one conversion per call at most, so loop() is never held up for more than one
// conversion (the decoder's timestamps come from D8's interrupt either way). Skipped while a frame is
// waiting to go out, so a transmit is never delayed.
void serviceAfr() {
  static uint32_t lastSampleUs = 0, lastReportMs = 0;
  static uint32_t sigSum = 0, gndSum = 0;
  static uint16_t sigN = 0, gndN = 0;
  if (txBusy) return;
  if (micros() - lastSampleUs >= AFR_SAMPLE_US) {
    lastSampleUs = micros();
    if (sigN <= gndN) {
      sigSum += analogRead(AFR_SIG_PIN);
      sigN++;
    } else {
      gndSum += analogRead(AFR_GND_PIN);
      gndN++;
    }
  }
  if (millis() - lastReportMs < AFR_PERIOD_MS || sigN == 0 || gndN == 0) return;
  lastReportMs = millis();
  int32_t diff = (int32_t)(sigSum / sigN) - (int32_t)(gndSum / gndN);
  sigSum = gndSum = 0;
  sigN = gndN = 0;
  if (diff < 0) diff = 0;  // the Zt-3's ground above its signal: read as 0 V
  int32_t mv = diff * ADC_REF_MV / ADC_FULL;
  int32_t afr = AFR_AT_0V_X100 + mv * (AFR_AT_5V_X100 - AFR_AT_0V_X100) / 5000;
  outStr("@AFR ");
  outNum((uint32_t)afr);
  outChar(' ');
  outNum((uint32_t)mv);
  outEnd();
}

void loop() {
  static uint32_t lastFrameMs = 0;
  static bool quiet = false;             // "# bus quiet" already reported
  static uint16_t droppedShown = 0;      // losses already reported
  static uint32_t linesDroppedShown = 0;

  if (!is_watchdog_reset_in_progress_for_upload) {
    WDT.refresh();
  }
  bool open = (bool)Serial;
  if (open && !hostOpen) {  // a host just opened the port
    hostOpen = true;
    announce();
  }
  hostOpen = open;

  serviceSerial();
  serviceEof();
  serviceAfr();

  // Report the frames received, checking our own echo among them.
  while (tail != head) {
    const Frame &f = queue[tail];
    serviceTxResult();  // a lost frame's winner must not be taken for our echo
    if (!DROP_GPS || !isGps(f)) printFrame(f);
    if (awaitingEcho) {  // the first frame after ours ends is ours
      checkEcho(f);
      awaitingEcho = false;
      txBusy = false;
    }
    if (f.err == ERR_NONE) digitalWrite(LED_PIN, !digitalRead(LED_PIN));
    tail = (tail + 1) % QUEUE_LEN;
    lastFrameMs = millis();
    quiet = false;
  }

  // Report anything lost: frames to a full queue, lines to a host that fell behind.
  noInterrupts();
  uint16_t d = dropped;
  interrupts();
  if (d != droppedShown) {
    outStr("# dropped ");
    outNum(d - droppedShown);
    outEnd();
    droppedShown = d;
  }
  if (linesDropped != linesDroppedShown) {
    outStr("# host fell behind: ");
    outNum(linesDropped - linesDroppedShown);
    outStr(" lines not sent");
    outEnd();
    linesDroppedShown = linesDropped;
  }

  if (!quiet && millis() - lastFrameMs > 3000) {  // no frames for 3 s: the car is asleep or off
    outLine("# bus quiet");
    quiet = true;
  }
}
