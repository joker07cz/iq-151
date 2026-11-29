Emulator of Czech 80s' school computer IQ-151 written in Java

feel free to use it for free... GPL3

Omikron


Features:
=========

* Basic 6, Basic G
* Video 32, Video 64
* Grafik
* Amos (both Assembler and Pascal)
* Debugger (both 8080 Z80 mnemonics)
* SD-Rom module
* Disk2 (Floppy) module


---

## Formát .isn, verze 1

Raw binární stream, bez komprese, vícebajtové hodnoty little-endian — stejně jako `.osn`.

| Offset | Velikost | Obsah |
|---|---|---|
| 0 | 3 | signatura `'I','S','N'` |
| 3 | 1 | verze = 1 |
| 4 | 10 | konfigurace: `main`, `monit`, `video`, `mem64`, `grafik`, `sdrom`, `disc2`, `audio`, `smartkeyboard`, `V64ena32` (zvuk, smart klávesnice se při načtení neporovnávají; `V64ena32` je stav Video64, ne konfigurace, a při načtení se nastaví ze snapshotu) |
| 14 | 16 | CPU: A, F, B, C, D, E, H, L, SP(lo,hi), PC(lo,hi), MEMPTR(lo,hi), regSim, příznakový bajt |
| 30 | 6 | stroj: `port80`, bootstrap, amosBank (`0xFF` = nepřepnuto), disc2mounted, páskový příznakový bajt, rezerva |
| 36 | 5 | 8255: výstup `pio.getState()` — CWR, PC, PB, PA, inte |
| 41 | 11 | 8259: icw1–4, ocw1–3, irr, isr, `state.ordinal()`, `intack.ordinal()` |
| 52 | 1 | grafikPresent |
| 53 | 4 | *jen s Grafikem:* D0, D1, D2, příznaky (Enabled/ShowGR/BitAcces/PenOn) |
| 57 | 16384 | *jen s Grafikem:* `GrafRam[64][256]` |
| … | 65536 | RAM `Ram[0..63]` po 1024 B |
| … | 2048 | VRAM `VRam[0..1]` po 1024 B |

Příznakový bajt CPU: bit0 `pendingEI`, bit1 `activeINT`, bit2 `halted`.
Páskový příznakový bajt: bit0 `khz1`, bit1 `tapein`, bit2 `tapeo`, bit3 `tapeout`, bit4 `tapestart`, bit5 `tapeinv`.

Velikost souboru: 84 025 B s Grafikem, 67 637 B bez něj.


---

## Záznam činnosti .iqr, verze 1

Záznam obsahuje počáteční snapshot a hodnoty, které procesor dostal z okolí: výsledky instrukcí `IN` a okamžiky přerušení
(INT 6 – 50 Hz, INT 5 – klávesa BR). Podle něj lze činnost přehrát bez klávesnice a bez periferií (SD-ROM a disketa se při
přehrávání neovládají; jejich hodnoty vracejí zaznamenané `IN`). Princip je stejný jako u formátu RZX ze ZX Spectra, pozice
událostí se ale neměří v T-stavech, nýbrž v počtu provedených instrukcí. Záznam proto nezávisí na rychlosti emulace ani na
volbě „INT zrychlovat s emulací“.

Emulátor nemodeluje zdržení periferií (wait states, např. modulu Grafik), záznam tedy odpovídá chování emulátoru, nikoli
reálného stroje. Přehrání je zaručeno jen se stejnou konfigurací modulů a stejnou sadou ROM; při neshodě se přehrávání odmítne.

Všechny vícebajtové hodnoty jsou little-endian. Soubor: signatura `IQR!`, verze (1 B), příznaky (1 B, zatím 0), pak bloky
`id` (1 B), délka (4 B), data:

| id | blok | obsah |
|---|---|---|
| 0x10 | tvůrce | řetězec UTF-8 |
| 0x20 | prostředí | konfigurace modulů (10 B jako v `.isn`), příznaky autostartu AMOS / FEL / SD-ROM (3 B), CRC32 sady ROM (4 B) |
| 0x30 | snapshot | obraz `.isn` (výchozí stav; další takový blok = rozdělení záznamu po zásahu mimo CPU) |
| 0x80 | framy | počet framů (4 B), délka dat po dekompresi (4 B), CRC32 stavu stroje (4 B), pak data komprimovaná deflate |
| 0xFF | konec | celkový počet framů (4 B) |

Frame = úsek činnosti mezi dvěma událostmi: počet instrukcí (varint), druh události, která frame ukončila (1 B: 0 = INT 6,
1 = INT 5, 2 = rozdělení záznamu, 3 = konec), počet instrukcí `IN` (varint) a dvojice (port, hodnota). Blok obsahuje nejvýše
50 framů. Kontrolní součet bloku je CRC32 stavu stroje (registry, RAM, VRAM, Grafik) těsně před událostí posledního framu
bloku. Při přehrávání se port každého `IN` porovnává se záznamem a po každém bloku se kontroluje součet; při neshodě se
přehrávání zastaví s hlášením o rozjezdu. Soubor bez bloku konce (např. po pádu) lze přehrát až do místa useknutí.

V menu File: *Start recording...* / *Stop recording* a *Play recording...* / *Stop playback*. Po skončení přehrávání se stroj
pozastaví a rychlost emulace se vrátí na 1×. Z příkazové řádky: `--record soubor.iqr`, `--play soubor.iqr`.

Rewind během záznamu: *Rewind recording 5 s* (Ctrl+Backspace) a *Rewind recording...* vrátí stroj i záznam o zvolený počet sekund
emulovaného času (nejvýše 5 minut zpět, přesnost zhruba sekunda), zahodí zaznamenanou odbočku; po zkratce (5 s) se přes obrazovku
odpočítá 3-2-1 a emulace pokračuje, po výběru z dialogu zůstane pozastavená. Záznam pokračuje od tohoto místa. Emulátor si za tím účelem každou sekundu ukládá komprimovaný snapshot na hranici bloku framů
a délku souboru v tu chvíli; při rewindu soubor ořízne na tuto délku.
