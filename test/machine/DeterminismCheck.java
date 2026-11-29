package machine;

import java.awt.event.KeyEvent;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import javax.swing.JPanel;

/**
 * Test determinismu emulatoru: základ pro záznam a přehrávání činnosti.
 *
 * Emulátor se řídí ručně (po jednotlivých tiscích ms20()), bez časovače a bez GUI,
 * a po každém tiku se porovnává snapshot stavu stroje (včetně počtu instrukcí
 * provedených v tiku). Vstup (klávesy, BR) se do stroje vkládá mezi tiky podle
 * skriptu závislého jen na čísle tiku.
 *
 * Scénáře:
 *   repeat   – dva běhy od Reset(true) musí být shodné (odhalí závislost na čase,
 *              neinicializovaný stav, vlákna);
 *   restore  – běh, snapshot, pokračování; pak obnovení snapshotu do téhož stroje
 *              a stejné pokračování musí dát totéž (odhalí stav, který .isn neukládá);
 *   restart  – totéž do nově vytvořeného stroje (jako po restartu emulátoru).
 *
 * Spuštění (headless):
 *   java -Djava.awt.headless=true -cp &lt;třídy&gt; machine.DeterminismCheck [intScaled]
 * Vrací kód 0 při shodě, 1 při rozdílu.
 */
public class DeterminismCheck {

    private static final JPanel SRC = new JPanel();
    private static final int[] KEYS = {
        KeyEvent.VK_A, KeyEvent.VK_B, KeyEvent.VK_C, KeyEvent.VK_1, KeyEvent.VK_2,
        KeyEvent.VK_SPACE, KeyEvent.VK_X, KeyEvent.VK_ENTER, KeyEvent.VK_Z, KeyEvent.VK_3
    };

    private static final int SNAP_TICK = 150;   // v tomto tiku není stisknutá žádná klávesa
    private static final int TOTAL_TICKS = 420;

    /** Posun skriptu vstupu o dany pocet tiku; jen pro negativni kontrolu citlivosti testu. */
    private static int scriptShift = 0;

    /** Výsledek jednoho tiku. */
    private static final class Tick {
        final byte[] snapshot;
        final long instr;

        Tick(byte[] snapshot, long instr) {
            this.snapshot = snapshot;
            this.instr = instr;
        }
    }

    // Konfigurace stroje; meni se argumenty prikazove radky (klic=hodnota).
    private static int cfgMain = 2, cfgMonitor = 10, cfgVideo64 = 0;
    private static boolean cfgGrafik = true, cfgMem64 = false;

    public static void main(String[] args) throws Exception {
        boolean intScaled = false;
        for (String arg : args) {
            if (arg.equalsIgnoreCase("intScaled")) {
                intScaled = true;
            } else if (arg.startsWith("main=")) {
                cfgMain = Integer.parseInt(arg.substring(5));
            } else if (arg.startsWith("monitor=")) {
                cfgMonitor = Integer.parseInt(arg.substring(8));
            } else if (arg.startsWith("video64=")) {
                cfgVideo64 = Integer.parseInt(arg.substring(8));
            } else if (arg.startsWith("grafik=")) {
                cfgGrafik = !arg.endsWith("0");
            } else if (arg.startsWith("mem64=")) {
                cfgMem64 = !arg.endsWith("0");
            } else {
                System.out.println("Neznamy argument: " + arg);
                System.exit(2);
            }
        }
        System.out.println("Konfigurace: main=" + cfgMain + " monitor=" + cfgMonitor + " video64=" + cfgVideo64
                + " grafik=" + cfgGrafik + " mem64=" + cfgMem64);
        int fail = 0;

        System.out.println("INT zrychlovat s emulaci: " + intScaled);

        // 1) repeat
        Iq a = newMachine(intScaled);
        List<Tick> ta = run(a, 0, TOTAL_TICKS);
        Iq b = newMachine(intScaled);
        List<Tick> tb = run(b, 0, TOTAL_TICKS);
        fail += report("repeat  (dva behy od resetu)", ta, tb, 0, a);

        // 2) restore do téhož stroje
        Iq c = newMachine(intScaled);
        run(c, 0, SNAP_TICK);
        byte[] snap = c.saveSnapshotToArray();
        List<Tick> t1 = run(c, SNAP_TICK, TOTAL_TICKS - SNAP_TICK);
        if (!c.loadSnapshotFromArray(snap)) {
            System.out.println("FAIL restore: " + c.getLastSnapshotError());
            fail++;
        } else {
            List<Tick> t2 = run(c, SNAP_TICK, TOTAL_TICKS - SNAP_TICK);
            fail += report("restore (snapshot do stejneho stroje)", t1, t2, SNAP_TICK, c);
        }

        // 3) restart: snapshot do nově vytvořeného stroje
        Iq d = newMachine(intScaled);
        if (!d.loadSnapshotFromArray(snap)) {
            System.out.println("FAIL restart: " + d.getLastSnapshotError());
            fail++;
        } else {
            List<Tick> t3 = run(d, SNAP_TICK, TOTAL_TICKS - SNAP_TICK);
            fail += report("restart (snapshot do noveho stroje)", t1, t3, SNAP_TICK, d);
        }

        // 4) negativni kontrola: stejny stroj, ale vstup posunuty o 1 tik, MUSI se lisit
        scriptShift = 1;
        Iq e = newMachine(intScaled);
        List<Tick> te = run(e, 0, TOTAL_TICKS);
        scriptShift = 0;
        boolean differs = false;
        for (int i = 0; i < TOTAL_TICKS && !differs; i++) {
            differs = !Arrays.equals(ta.get(i).snapshot, te.get(i).snapshot);
        }
        if (differs) {
            System.out.println("OK   kontrola citlivosti: posunuty vstup se odhalil");
        } else {
            System.out.println("FAIL kontrola citlivosti: posunuty vstup se NEODHALIL, test je necitlivy");
            fail++;
        }

        // 5) stav se behem behu opravdu meni (jinak by shoda nic neznamenala)
        java.util.Set<Integer> distinct = new java.util.HashSet<Integer>();
        for (Tick tk : ta) {
            distinct.add(Arrays.hashCode(tk.snapshot));
        }
        System.out.println("INFO rozdilnych stavu behem behu: " + distinct.size() + " z " + ta.size() + " tiku");
        if (distinct.size() < 20) {
            System.out.println("FAIL stav se skoro nemeni, test nema vypovidaci hodnotu");
            fail++;
        }

        System.out.println(fail == 0 ? "VSE SHODNE" : "ROZDILY: " + fail);
        System.exit(fail == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ stroj

    static Iq newMachine(boolean intScaled) throws Exception {
        Iq iq = new Iq();

        // Konstruktor Iq cte JIQ151.config (LoadConfig) a prepise globalni nastaveni, proto se
        // konfigurace nastavuje az po nem - jak globalne (autostart hacky v CPU), tak v Config stroje.
        utils.Config.mainmodule = cfgMain;
        utils.Config.monitor = cfgMonitor;
        utils.Config.grafik = cfgGrafik;
        utils.Config.sdrom = false;
        utils.Config.sdromautorun = false;
        utils.Config.felautorun = false;
        utils.Config.amosautorun = false;
        utils.Config.bDisc2 = false;
        utils.Config.audio = false;
        utils.Config.smartkeyboard = false;
        utils.Config.mem64 = cfgMem64;
        utils.Config.video64 = cfgVideo64;
        Config c = iq.getConfig();
        c.setMain((byte) cfgMain);
        c.setMonitor((byte) cfgMonitor);
        c.setVideo((byte) cfgVideo64);
        c.setMem64(cfgMem64);
        c.setGrafik(cfgGrafik);
        c.setSDRom(false);
        c.setDisc2(false);
        c.setAudio(false);
        c.setSmartKbd(false);

        // Casovac, ktery nic nespousti: tiky rizime rucne.
        Field tim = Iq.class.getDeclaredField("tim");
        tim.setAccessible(true);
        ((Timer) tim.get(iq)).cancel();
        tim.set(iq, new Timer("noop", true) {
            @Override
            public void scheduleAtFixedRate(TimerTask task, long delay, long period) {
            }
        });

        iq.setIntScaled(intScaled);
        iq.Reset(true);                 // konci startEmulation(): paused = false, bez planovace
        return iq;
    }

    private static List<Tick> run(Iq iq, int fromTick, int count) {
        List<Tick> out = new ArrayList<Tick>(count);
        for (int i = 0; i < count; i++) {
            int t = fromTick + i;
            inject(iq, t);
            long before = iq.cpu.instrCount;
            iq.ms20();
            out.add(new Tick(iq.saveSnapshotToArray(), iq.cpu.instrCount - before));
        }
        return out;
    }

    /** Skript vstupu: jen funkce cisla tiku (stisk a uvolneni klaves, jednou BR). */
    static void inject(Iq iq, int tick) {
        int t = tick - scriptShift;
        Keyboard kb = iq.getKeyboard();
        for (int i = 0; i < KEYS.length; i++) {
            int press = 30 + 9 * i;
            if (t == press) {
                kb.keyPressed(new KeyEvent(SRC, KeyEvent.KEY_PRESSED, 0L, 0, KEYS[i], KeyEvent.CHAR_UNDEFINED));
            } else if (t == press + 3) {
                kb.keyReleased(new KeyEvent(SRC, KeyEvent.KEY_RELEASED, 0L, 0, KEYS[i], KeyEvent.CHAR_UNDEFINED));
            }
        }
        if (t == 220) {
            kb.keyPressed(new KeyEvent(SRC, KeyEvent.KEY_PRESSED, 0L, 0, KeyEvent.VK_F6, KeyEvent.CHAR_UNDEFINED));
        } else if (t == 223) {
            kb.keyReleased(new KeyEvent(SRC, KeyEvent.KEY_RELEASED, 0L, 0, KeyEvent.VK_F6, KeyEvent.CHAR_UNDEFINED));
        }
    }

    // ---------------------------------------------------------------- vysledek

    private static int report(String name, List<Tick> x, List<Tick> y, int fromTick, Iq iq) {
        int n = Math.min(x.size(), y.size());
        for (int i = 0; i < n; i++) {
            Tick p = x.get(i);
            Tick q = y.get(i);
            boolean sameState = Arrays.equals(p.snapshot, q.snapshot);
            boolean sameInstr = p.instr == q.instr;
            if (!sameState || !sameInstr) {
                System.out.println("FAIL " + name + ": prvni rozdil v tiku " + (fromTick + i)
                        + " (instrukci " + p.instr + " vs " + q.instr + ")");
                if (!sameState) {
                    describeDiff(p.snapshot, q.snapshot);
                }
                return 1;
            }
        }
        System.out.println("OK   " + name + ": " + n + " tiku shodnych, instrukci celkem "
                + x.stream().mapToLong(tk -> tk.instr).sum());
        return 0;
    }

    private static void describeDiff(byte[] p, byte[] q) {
        int first = -1;
        int count = 0;
        int len = Math.min(p.length, q.length);
        for (int i = 0; i < len; i++) {
            if (p[i] != q[i]) {
                if (first < 0) {
                    first = i;
                }
                count++;
            }
        }
        if (p.length != q.length) {
            System.out.println("     ruzna delka snapshotu: " + p.length + " vs " + q.length);
        }
        if (first >= 0) {
            boolean grafik = p.length > 52 && p[52] != 0;
            System.out.println("     rozdilnych bajtu: " + count + ", prvni na offsetu " + first
                    + " (" + section(first, grafik) + "): "
                    + String.format("0x%02X vs 0x%02X", p[first] & 0xff, q[first] & 0xff));
        }
    }

    /** Pojmenovani oblasti snapshotu .isn podle offsetu (viz format v1). */
    private static String section(int off, boolean grafik) {
        if (off < 4) return "hlavicka";
        if (off < 14) return "konfigurace";
        if (off < 30) {
            String[] cpu = {"A", "F", "B", "C", "D", "E", "H", "L", "SP lo", "SP hi", "PC lo", "PC hi",
                "MEMPTR lo", "MEMPTR hi", "SIM", "priznaky CPU"};
            return "CPU " + cpu[off - 14];
        }
        if (off < 36) {
            String[] m = {"port 0x80", "bootstrap", "banka AMOS", "Disc2", "pasku priznaky", "rezerva"};
            return "stroj " + m[off - 30];
        }
        if (off < 41) return "8255";
        if (off < 52) return "8259";
        if (off == 52) return "Grafik pritomen";
        int pos = 53;
        if (grafik) {
            if (off < 57) return "Grafik porty";
            if (off < 57 + 16384) return "Grafik RAM +" + (off - 57);
            pos = 57 + 16384;
        }
        if (off < pos + 65536) {
            int r = off - pos;
            return "RAM adresa 0x" + Integer.toHexString(r).toUpperCase();
        }
        return "VRAM +" + (off - pos - 65536);
    }
}
